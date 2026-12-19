package id.muse.multidesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// One WebView, one account at a time. An account's cookie jar is snapshotted
// into SharedPreferences on switch and restored before the page loads, so each
// profile keeps its own muse session (`hatch_sess`) without needing separate
// browser processes. That is what keeps the app usable with a dozen accounts on
// a 2 GB 32-bit phone: exactly one renderer, never one per account.
//
// Connectors (Facebook, Instagram, Google, Apple, Microsoft, Meta) do not log in
// inside the WebView - those providers refuse embedded browsers and the user is
// already signed in on their phone. The popup URL is handed straight to the
// native app that owns the domain (facebook.com -> Facebook, instagram.com ->
// Instagram, ...) or, when that app is missing, to a real browser; the launcher
// comes back to the page once the external app returns.
public class MainActivity extends Activity {
  private static final String HOME = "https://muse.ai/";
  private static final String LATEST_RELEASE_URL =
      "https://api.github.com/repos/famgua-gif/Muse-multidesk-mobile/releases/latest";
  private static final String UPDATE_PREFS = "muse_multidesk_update";

  private static final String[] COOKIE_HOSTS = {
    "https://muse.ai/",
    "https://www.muse.ai/",
    "https://app.muse.ai/"
  };

  // Login host -> native app packages, in the order they should be tried.
  private static final String[][] NATIVE_APPS = {
    {"facebook.com", "com.facebook.katana", "com.facebook.lite"},
    {"fb.me", "com.facebook.katana", "com.facebook.lite"},
    {"fb.com", "com.facebook.katana", "com.facebook.lite"},
    {"messenger.com", "com.facebook.orca", "com.facebook.katana"},
    {"instagram.com", "com.instagram.android"},
    {"threads.net", "com.instagram.barcelona"},
    {"whatsapp.com", "com.whatsapp"},
    {"wa.me", "com.whatsapp"}
  };

  private static final String[] CONNECTOR_HOSTS = {
    "facebook.com",
    "fb.me",
    "fb.com",
    "messenger.com",
    "instagram.com",
    "threads.net",
    "whatsapp.com",
    "accounts.meta.com",
    "accounts.google.com",
    "accounts.youtube.com",
    "appleid.apple.com",
    "login.microsoftonline.com"
  };

  private static final String[] BROWSER_PACKAGES = {
    "com.android.chrome",
    "com.brave.browser",
    "org.mozilla.firefox",
    "com.microsoft.emmx",
    "com.sec.android.app.sbrowser"
  };

  // Runs before the page's own scripts see window.open. Routing through the
  // bridge avoids a second WebView entirely for the common case.
  private static final String HOOK_JS =
      "(function(){"
      + "if(window.__museHooked)return;window.__museHooked=true;"
      + "var o=window.open;"
      + "window.open=function(u){"
      + "  if(u){try{MuseBridge.open(String(u));}catch(e){}}"
      + "  return null;"
      + "};"
      + "})()";

  private SharedPreferences prefs;
  private JSONArray accounts;
  private int activeId = 1;

  private WebView web;
  private ProgressBar bar;
  private Button accountBtn;
  private Button updateBtn;
  private final Handler ui = new Handler(Looper.getMainLooper());

  private boolean leftForAuth;
  private long leftAt;
  private String pendingLs;
  private WebView popup;

  private NotifStore notifStore;
  private Button notifBtn;
  private Button groupBtn;
  private TextView taskStatus;
  private boolean automating;
  private Runnable afterPageLoad;
  private int loadToken;
  private int scanToken;

  // Unified group chat controls (overlay on top of the single WebView).
  private LinearLayout groupPanel;
  private LinearLayout groupMessages;
  private ScrollView groupScroll;
  private EditText groupInput;
  private Button groupSend;
  private TextView groupPartLabel;
  private TextView groupStatus;
  private boolean groupSending;

  // Auto-update state: the app polls the GitHub release feed and, when a newer
  // tag than its own versionName is published there, offers the release APK.
  private String latestTag;
  private String latestApkUrl;
  private boolean checkingUpdate;
  private boolean downloadingUpdate;
  private boolean waitingInstallPermission;
  private long lastUpdateCheck;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    prefs = getSharedPreferences("muse_multidesk", MODE_PRIVATE);
    notifStore = new NotifStore(prefs);
    loadAccounts();
    activeId = prefs.getInt("active", 1);
    if (findAccount(activeId) == null) {
      JSONObject first = accounts.optJSONObject(0);
      activeId = first == null ? 1 : first.optInt("id", 1);
    }

    buildUi();
    restoreCookies(activeId);
    pendingLs = prefs.getString("ls_" + activeId, null);
    updateAccountLabel();
    web.loadUrl(HOME);
    ui.postDelayed(() -> checkUpdate(true), 1200);
  }

  /* ---------- UI ---------- */

  private void buildUi() {
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(Color.parseColor("#0f1016"));

    HorizontalScrollView topScroll = new HorizontalScrollView(this);
    topScroll.setHorizontalScrollBarEnabled(false);
    topScroll.setBackgroundColor(Color.parseColor("#171923"));
    topScroll.setFillViewport(true);

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    top.setGravity(Gravity.CENTER_VERTICAL);
    int pad = dp(6);
    top.setPadding(pad, pad, pad, pad);

    LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
    btnLp.rightMargin = dp(4);

    accountBtn = new Button(this);
    accountBtn.setAllCaps(false);
    accountBtn.setText("Akun");
    accountBtn.setTextColor(Color.parseColor("#e7e9f3"));
    accountBtn.setBackgroundColor(Color.parseColor("#1e2130"));
    accountBtn.setOnClickListener(v -> showAccounts());
    top.addView(accountBtn, btnLp);

    notifBtn = new Button(this);
    notifBtn.setAllCaps(false);
    notifBtn.setText("Notif");
    notifBtn.setTextColor(Color.parseColor("#e7e9f3"));
    notifBtn.setBackgroundColor(Color.parseColor("#1e2130"));
    notifBtn.setOnClickListener(v -> showNotifCenter());
    top.addView(notifBtn, btnLp);

    groupBtn = new Button(this);
    groupBtn.setAllCaps(false);
    groupBtn.setText("Grup");
    groupBtn.setTextColor(Color.parseColor("#e7e9f3"));
    groupBtn.setBackgroundColor(Color.parseColor("#1e2130"));
    groupBtn.setOnClickListener(v -> openGroupPanel());
    top.addView(groupBtn, btnLp);

    Button reload = new Button(this);
    reload.setAllCaps(false);
    reload.setText("Reload");
    reload.setTextColor(Color.parseColor("#e7e9f3"));
    reload.setBackgroundColor(Color.parseColor("#1e2130"));
    reload.setOnClickListener(v -> {
      if (web != null) web.reload();
    });
    top.addView(reload, btnLp);

    TextView spacer = new TextView(this);
    top.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

    updateBtn = new Button(this);
    updateBtn.setAllCaps(false);
    updateBtn.setText("Update");
    updateBtn.setTextColor(Color.parseColor("#0f1016"));
    updateBtn.setBackgroundColor(Color.parseColor("#6c8cff"));
    updateBtn.setVisibility(View.GONE);
    updateBtn.setOnClickListener(v -> promptUpdate());
    LinearLayout.LayoutParams updateLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
    updateLp.rightMargin = dp(4);
    top.addView(updateBtn, updateLp);

    topScroll.addView(top, new HorizontalScrollView.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
    root.addView(topScroll, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

    taskStatus = new TextView(this);
    taskStatus.setTextSize(12);
    taskStatus.setTextColor(Color.parseColor("#c9d1ff"));
    taskStatus.setBackgroundColor(Color.parseColor("#1e2130"));
    taskStatus.setPadding(dp(10), dp(5), dp(10), dp(5));
    taskStatus.setVisibility(View.GONE);
    root.addView(taskStatus, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    FrameLayout holder = new FrameLayout(this);
    web = new WebView(this);
    web.setBackgroundColor(Color.parseColor("#0f1016"));
    web.setOverScrollMode(View.OVER_SCROLL_NEVER);
    web.addJavascriptInterface(new Bridge(), "MuseBridge");
    web.setWebViewClient(new WebViewClient() {
      @Override
      public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
        return handleMainNav(req.getUrl());
      }

      @Override
      public boolean shouldOverrideUrlLoading(WebView v, String url) {
        return handleMainNav(Uri.parse(url));
      }

      @Override
      public void onPageStarted(WebView v, String url, Bitmap favicon) {
        // Best-effort early hook; onPageStarted runs before the user can tap a
        // connector button, which is all the timing this needs.
        v.evaluateJavascript(HOOK_JS, null);
      }

      @Override
      public void onPageFinished(WebView v, String url) {
        v.evaluateJavascript(HOOK_JS, null);
        restoreLocalStorageOnce();
        if (automating) {
          firePageLoad();
        } else {
          scheduleScan(v, url);
        }
      }
    });
    web.setWebChromeClient(new WebChromeClient() {
      @Override
      public void onProgressChanged(WebView v, int progress) {
        bar.setProgress(progress);
        bar.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE);
      }

      @Override
      public boolean onCreateWindow(WebView v, boolean isDialog, boolean isUserGesture, Message msg) {
        return openTempPopup(msg);
      }
    });

    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setSupportMultipleWindows(true);
    s.setJavaScriptCanOpenWindowsAutomatically(true);
    s.setDatabaseEnabled(true);
    s.setLoadWithOverviewMode(true);
    s.setUseWideViewPort(true);
    // Autoplay is the single biggest frame-drop source on a Helio G35.
    s.setMediaPlaybackRequiresUserGesture(true);
    s.setAllowFileAccess(false);
    s.setAllowContentAccess(false);
    s.setGeolocationEnabled(false);
    s.setSaveFormData(false);
    s.setCacheMode(WebSettings.LOAD_DEFAULT);
    // Some providers sniff the "; wv" token and refuse the page outright.
    String ua = s.getUserAgentString();
    if (ua != null && ua.contains("; wv")) {
      s.setUserAgentString(ua.replace("; wv", ""));
    }

    CookieManager.getInstance().setAcceptCookie(true);
    CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

    holder.addView(web, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(100);
    holder.addView(bar, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP));

    root.addView(holder, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    FrameLayout screen = new FrameLayout(this);
    screen.addView(root, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    buildGroupPanel(screen);
    setContentView(screen);
    updateNotifBadge();
  }

  private int dp(int v) {
    return Math.round(v * getResources().getDisplayMetrics().density);
  }

  private void updateAccountLabel() {
    JSONObject acc = findAccount(activeId);
    String name = acc == null ? "Akun" : acc.optString("name", "Akun");
    accountBtn.setText(name);
  }

  /* ---------- Popups and connector handoff ---------- */

  public final class Bridge {
    @JavascriptInterface
    public void open(String url) {
      if (url == null) return;
      ui.post(() -> routePopup(Uri.parse(url)));
    }
  }

  // window.open is already intercepted by HOOK_JS; this path is only reached for
  // <a target="_blank"> clicks. A throwaway WebView is created just to learn the
  // URL, then destroyed immediately so the extra renderer never lingers.
  private boolean openTempPopup(Message msg) {
    if (!(msg.obj instanceof WebView.WebViewTransport)) return false;
    WebView p = new WebView(this);
    WebSettings ps = p.getSettings();
    ps.setJavaScriptEnabled(false);
    ps.setBlockNetworkLoads(true);
    p.setWebViewClient(new WebViewClient() {
      @Override
      public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
        routePopup(req.getUrl());
        dropTempPopup();
        return true;
      }

      @Override
      public boolean shouldOverrideUrlLoading(WebView v, String url) {
        routePopup(Uri.parse(url));
        dropTempPopup();
        return true;
      }
    });
    popup = p;
    WebView.WebViewTransport transport = (WebView.WebViewTransport) msg.obj;
    transport.setWebView(p);
    msg.sendToTarget();
    return true;
  }

  private void dropTempPopup() {
    final WebView p = popup;
    popup = null;
    if (p == null) return;
    // The transport may still be attaching; give it a beat before teardown.
    ui.postDelayed(() -> {
      try {
        p.stopLoading();
        p.loadUrl("about:blank");
        p.removeAllViews();
        p.destroy();
      } catch (Exception ignored) {
      }
    }, 300);
  }

  // Route a popup URL: native app first for connector hosts, then a real
  // browser, and muse's own pages back into the main view.
  private boolean routePopup(Uri uri) {
    String scheme = lower(uri.getScheme());
    if (scheme.equals("about") || scheme.equals("javascript") || scheme.equals("data") || scheme.equals("blob")) {
      return false;
    }
    if (scheme.equals("intent")) {
      openIntentUri(uri);
      return true;
    }
    if (!scheme.equals("http") && !scheme.equals("https")) {
      openExternal(uri);
      return true;
    }
    if (openInNativeApp(uri)) {
      markAuth();
      return true;
    }
    String host = lower(uri.getHost());
    if (isConnectorHost(host)) {
      if (openInBrowser(uri)) markAuth();
      return true;
    }
    // Ordinary popup page (muse's own signpost etc.): load it in the main view.
    web.loadUrl(uri.toString());
    return true;
  }

  private boolean handleMainNav(Uri uri) {
    String scheme = lower(uri.getScheme());
    if (scheme.equals("http") || scheme.equals("https")) {
      if (openInNativeApp(uri)) {
        markAuth();
        return true;
      }
      String host = lower(uri.getHost());
      if (isConnectorHost(host)) {
        if (openInBrowser(uri)) markAuth();
        return true;
      }
      return false;
    }
    if (scheme.equals("intent")) return openIntentUri(uri);
    if (scheme.equals("about") || scheme.equals("javascript") || scheme.equals("data") || scheme.equals("blob")) {
      return false;
    }
    openExternal(uri);
    return true;
  }

  private boolean openInNativeApp(Uri uri) {
    String host = lower(uri.getHost());
    for (String[] row : NATIVE_APPS) {
      if (!host.equals(row[0]) && !host.endsWith("." + row[0])) continue;
      for (int i = 1; i < row.length; i++) {
        Intent it = new Intent(Intent.ACTION_VIEW, uri);
        it.setPackage(row[i]);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
          startActivity(it);
          return true;
        } catch (ActivityNotFoundException ignored) {
        } catch (SecurityException ignored) {
        }
      }
    }
    return false;
  }

  private boolean openInBrowser(Uri uri) {
    for (String pkg : BROWSER_PACKAGES) {
      Intent it = new Intent(Intent.ACTION_VIEW, uri);
      it.setPackage(pkg);
      it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      try {
        startActivity(it);
        return true;
      } catch (ActivityNotFoundException ignored) {
      } catch (SecurityException ignored) {
      }
    }
    Intent it = new Intent(Intent.ACTION_VIEW, uri);
    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    try {
      startActivity(it);
      return true;
    } catch (ActivityNotFoundException ignored) {
      return false;
    }
  }

  private void openExternal(Uri uri) {
    try {
      Intent it = new Intent(Intent.ACTION_VIEW, uri);
      it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      startActivity(it);
      markAuth();
    } catch (ActivityNotFoundException ignored) {
    }
  }

  private boolean openIntentUri(Uri uri) {
    Intent parsed = null;
    try {
      parsed = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
    } catch (Exception ignored) {
    }
    if (parsed != null) {
      try {
        startActivity(parsed);
        markAuth();
        return true;
      } catch (ActivityNotFoundException ignored) {
      }
      String fallback = parsed.getStringExtra("browser_fallback_url");
      if (fallback != null && !fallback.isEmpty()) {
        openInBrowser(Uri.parse(fallback));
        markAuth();
        return true;
      }
    }
    String raw = uri.toString().replaceFirst("^intent:", "");
    try {
      openInBrowser(Uri.parse(raw));
      markAuth();
      return true;
    } catch (Exception ignored) {
      return true;
    }
  }

  private void markAuth() {
    leftForAuth = true;
    leftAt = System.currentTimeMillis();
  }

  private static String lower(String s) {
    return s == null ? "" : s.toLowerCase();
  }

  private static boolean isConnectorHost(String host) {
    for (String h : CONNECTOR_HOSTS) {
      if (host.equals(h) || host.endsWith("." + h)) return true;
    }
    return false;
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (web != null) web.resumeTimers();
    // Returned from the native app / browser that completed a provider login:
    // the connector state lives on muse's side, so reload to show it.
    if (leftForAuth && System.currentTimeMillis() - leftAt > 800) {
      leftForAuth = false;
      if (web != null) web.reload();
    }
    if (waitingInstallPermission && canInstallPackages()) {
      waitingInstallPermission = false;
      startUpdateDownload();
    }
  }

  /* ---------- Auto-update from GitHub releases ---------- */

  private String appVersion() {
    try {
      return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
    } catch (Exception e) {
      return "0";
    }
  }

  private boolean canInstallPackages() {
    try {
      return getPackageManager().canRequestPackageInstalls();
    } catch (Exception e) {
      return false;
    }
  }

  // "v1.2.3" vs "1.2.2" -> positive when the tag is newer.
  private static int compareVersions(String a, String b) {
    String[] x = cleanVersion(a).split("\\.");
    String[] y = cleanVersion(b).split("\\.");
    int n = Math.max(x.length, y.length);
    for (int i = 0; i < n; i++) {
      int xi = i < x.length ? parseIntOrZero(x[i]) : 0;
      int yi = i < y.length ? parseIntOrZero(y[i]) : 0;
      if (xi != yi) return xi > yi ? 1 : -1;
    }
    return 0;
  }

  private static String cleanVersion(String v) {
    if (v == null) return "0";
    String s = v.trim();
    if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
    int dash = s.indexOf('-');
    if (dash > 0) s = s.substring(0, dash);
    return s.isEmpty() ? "0" : s;
  }

  private static int parseIntOrZero(String s) {
    try {
      return Integer.parseInt(s.replaceAll("[^0-9].*$", ""));
    } catch (Exception e) {
      return 0;
    }
  }

  private void checkUpdate(boolean silent) {
    if (checkingUpdate || downloadingUpdate) return;
    long now = System.currentTimeMillis();
    if (silent && now - lastUpdateCheck < 60000L) return;
    lastUpdateCheck = now;
    checkingUpdate = true;
    new Thread(() -> {
      String tag = null;
      String url = null;
      HttpURLConnection c = null;
      try {
        c = (HttpURLConnection) new URL(LATEST_RELEASE_URL).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(12000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "MuseMultidesk-Android");
        if (c.getResponseCode() == 200) {
          ByteArrayOutputStream bo = new ByteArrayOutputStream();
          try (InputStream in = c.getInputStream()) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
          }
          JSONObject o = new JSONObject(bo.toString("UTF-8"));
          tag = o.optString("tag_name", "");
          JSONArray assets = o.optJSONArray("assets");
          if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
              JSONObject a = assets.optJSONObject(i);
              if (a == null) continue;
              String name = a.optString("name", "");
              if (name.endsWith(".apk")) {
                url = a.optString("browser_download_url", null);
                break;
              }
            }
          }
        }
      } catch (Exception ignored) {
      } finally {
        if (c != null) c.disconnect();
      }
      final String foundTag = tag;
      final String foundUrl = url;
      ui.post(() -> {
        checkingUpdate = false;
        if (foundTag == null || foundTag.isEmpty() || foundUrl == null || foundUrl.isEmpty()) {
          if (!silent) Toast.makeText(this, "Gagal cek update", Toast.LENGTH_SHORT).show();
          return;
        }
        if (compareVersions(foundTag, appVersion()) <= 0) {
          updateBtn.setVisibility(View.GONE);
          if (!silent) {
            Toast.makeText(this, "Sudah versi terbaru (" + appVersion() + ")", Toast.LENGTH_SHORT).show();
          }
          return;
        }
        latestTag = foundTag;
        latestApkUrl = foundUrl;
        updateBtn.setText("Update " + foundTag);
        updateBtn.setVisibility(View.VISIBLE);
        if (!silent) promptUpdate();
      });
    }, "muse-update-check").start();
  }

  private void promptUpdate() {
    if (latestTag == null || latestApkUrl == null) {
      checkUpdate(false);
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle("Update tersedia")
        .setMessage("Versi " + latestTag + " sudah di GitHub (terpasang: " + appVersion() + "). Unduh dan pasang sekarang?")
        .setPositiveButton("Update sekarang", (d, w) -> startUpdateDownload())
        .setNegativeButton("Nanti", null)
        .show();
  }

  private void startUpdateDownload() {
    if (downloadingUpdate || latestApkUrl == null) return;
    if (!canInstallPackages()) {
      waitingInstallPermission = true;
      Toast.makeText(this, "Izinkan install aplikasi ini, lalu kembali", Toast.LENGTH_LONG).show();
      try {
        Intent it = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + getPackageName()));
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(it);
      } catch (Exception e) {
        Toast.makeText(this, "Buka Setelan > Install unknown apps", Toast.LENGTH_LONG).show();
      }
      return;
    }
    downloadingUpdate = true;
    updateBtn.setEnabled(false);
    updateBtn.setText("Mengunduh...");
    Toast.makeText(this, "Mengunduh update " + latestTag, Toast.LENGTH_SHORT).show();
    final String url = latestApkUrl;
    new Thread(() -> {
      boolean ok = false;
      HttpURLConnection c = null;
      File tmp = new File(getCacheDir(), ApkProvider.FILE_NAME + ".part");
      File out = ApkProvider.file(this);
      try {
        c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "MuseMultidesk-Android");
        if (c.getResponseCode() == 200) {
          try (InputStream in = c.getInputStream();
               OutputStream os = new FileOutputStream(tmp)) {
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) os.write(b, 0, n);
            os.flush();
          }
          ok = tmp.length() > 0 && tmp.renameTo(out);
        } else if (out.exists() && out.length() > 0) {
          ok = true; // already downloaded earlier
        }
      } catch (Exception ignored) {
      } finally {
        if (c != null) c.disconnect();
        if (tmp.exists()) tmp.delete();
      }
      final boolean done = ok;
      ui.post(() -> {
        downloadingUpdate = false;
        updateBtn.setEnabled(true);
        if (!done) {
          updateBtn.setText("Update " + (latestTag == null ? "" : latestTag));
          Toast.makeText(this, "Gagal mengunduh update", Toast.LENGTH_SHORT).show();
          return;
        }
        installUpdate();
      });
    }, "muse-update-download").start();
  }

  private void installUpdate() {
    File f = ApkProvider.file(this);
    if (!f.exists() || f.length() == 0) {
      Toast.makeText(this, "File update tidak ada", Toast.LENGTH_SHORT).show();
      return;
    }
    if (!canInstallPackages()) {
      waitingInstallPermission = true;
      try {
        Intent it = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + getPackageName()));
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(it);
      } catch (Exception ignored) {
      }
      return;
    }
    try {
      Intent it = new Intent(Intent.ACTION_VIEW);
      it.setDataAndType(ApkProvider.uri(), ApkProvider.MIME);
      it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
      startActivity(it);
    } catch (Exception e) {
      Toast.makeText(this, "Gagal membuka installer", Toast.LENGTH_SHORT).show();
    }
  }

  /* ---------- Single-WebView automation plumbing ---------- */

  private static boolean isMuseUrl(String url) {
    if (url == null) return false;
    String host = lower(Uri.parse(url).getHost());
    return host.equals("muse.ai") || host.endsWith(".muse.ai");
  }

  private void updateNotifBadge() {
    if (notifBtn == null || notifStore == null) return;
    int n = notifStore.total();
    notifBtn.setText(n > 0 ? "Notif (" + n + ")" : "Notif");
  }

  private void setTaskStatus(boolean show, String msg) {
    if (taskStatus == null) return;
    taskStatus.setVisibility(show ? View.VISIBLE : View.GONE);
    if (msg != null) taskStatus.setText(msg);
  }

  private void beginAutomation(String msg) {
    automating = true;
    accountBtn.setEnabled(false);
    notifBtn.setEnabled(false);
    groupBtn.setEnabled(false);
    setTaskStatus(true, msg == null ? "" : msg);
  }

  private void awaitPageLoad(final Runnable r) {
    afterPageLoad = r;
    final int tok = ++loadToken;
    ui.postDelayed(() -> {
      if (tok == loadToken && afterPageLoad == r) {
        afterPageLoad = null;
        r.run();
      }
    }, 25000);
  }

  private void firePageLoad() {
    ++loadToken;
    final Runnable r = afterPageLoad;
    afterPageLoad = null;
    if (r != null) ui.postDelayed(r, 800);
  }

  private void activateSession(int id) {
    activeId = id;
    prefs.edit().putInt("active", id).apply();
    restoreCookies(id);
    pendingLs = prefs.getString("ls_" + id, null);
    updateAccountLabel();
  }

  private void finishAutomation(final int backId, final String backUrl, final String message) {
    activateSession(backId);
    awaitPageLoad(() -> {
      automating = false;
      accountBtn.setEnabled(true);
      notifBtn.setEnabled(true);
      groupBtn.setEnabled(true);
      setTaskStatus(false, "");
      updateNotifBadge();
      if (message != null && !message.isEmpty()) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
      }
    });
    web.loadUrl(backUrl == null || backUrl.isEmpty() ? HOME : backUrl);
  }

  /* ---------- Unified notifications ---------- */

  private void scheduleScan(WebView v, String url) {
    if (!isMuseUrl(url)) return;
    final int tok = ++scanToken;
    ui.postDelayed(() -> {
      if (tok == scanToken && !automating && web != null) scanPage(0, false, null);
    }, 1100);
  }

  private void scanPage(final int depth, final boolean autoBell, final Runnable done) {
    if (web == null) {
      if (done != null) done.run();
      return;
    }
    web.evaluateJavascript(Scripts.scan(autoBell), value -> {
      boolean navigated = false;
      boolean navigatedLater = false;
      try {
        if (value != null && !"null".equals(value)) {
          JSONObject res = new JSONObject(value);
          JSONArray items = res.optJSONArray("items");
          if (items != null && items.length() > 0) {
            JSONArray clean = new JSONArray();
            for (int i = 0; i < items.length(); i++) {
              JSONObject it = items.optJSONObject(i);
              if (it == null) continue;
              JSONObject o = new JSONObject();
              o.put("title", it.optString("title", "").trim());
              o.put("label", it.optString("label", "").trim());
              String u = it.optString("url", "");
              if (u.isEmpty() || !isMuseUrl(u)) u = "https://muse.ai/";
              o.put("url", u);
              o.put("ts", System.currentTimeMillis());
              clean.put(o);
            }
            if (clean.length() > 0) {
              notifStore.replace(activeId, clean);
              updateNotifBadge();
            }
          } else if (autoBell && depth < 1) {
            String href = res.optString("bellHref", "");
            String abs = "";
            if (href.startsWith("/") && !href.startsWith("//")) {
              abs = "https://muse.ai" + href;
            } else if (href.startsWith("https://muse.ai/")) {
              abs = href;
            }
            if (!abs.isEmpty()) {
              navigated = true;
              awaitPageLoad(() -> ui.postDelayed(
                  () -> scanPage(depth + 1, true, done), 900));
              web.loadUrl(abs);
            } else if (res.optBoolean("clickedBell", false)) {
              navigated = true;
              navigatedLater = true;
              ui.postDelayed(() -> scanPage(depth + 1, true, done), 1600);
            }
          }
        }
      } catch (Exception ignored) {
      }
      if (!navigated && !navigatedLater && done != null) done.run();
    });
  }

  private void showNotifCenter() {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    int pad = dp(16);
    box.setPadding(pad, dp(8), pad, dp(4));

    ScrollView sv = new ScrollView(this);
    LinearLayout list = new LinearLayout(this);
    list.setOrientation(LinearLayout.VERTICAL);
    int total = 0;
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      int id = a.optInt("id");
      JSONArray items = notifStore.list(id);
      if (items.length() == 0) continue;
      total += items.length();
      TextView head = new TextView(this);
      head.setText(mentionLabel(a) + " — " + a.optString("name", "Akun"));
      head.setTextColor(Color.parseColor("#c9d1ff"));
      head.setTextSize(13);
      head.setPadding(0, dp(8), 0, dp(2));
      list.addView(head);
      for (int j = 0; j < items.length(); j++) {
        JSONObject it = items.optJSONObject(j);
        if (it == null) continue;
        TextView row = new TextView(this);
        row.setText("• " + it.optString("title", "Permintaan akses"));
        row.setTextColor(Color.parseColor("#e7e9f3"));
        row.setTextSize(13);
        row.setPadding(dp(8), dp(4), 0, dp(4));
        list.addView(row);
      }
    }
    if (total == 0) {
      TextView empty = new TextView(this);
      empty.setText("Belum ada permintaan persetujuan. Tekan \"Cek semua akun\" untuk memindai tiap akun.");
      empty.setTextColor(Color.parseColor("#9aa4c7"));
      empty.setTextSize(13);
      empty.setPadding(0, dp(8), 0, dp(8));
      list.addView(empty);
    }
    sv.addView(list, new ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    box.addView(sv, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(280)));

    final AlertDialog[] ref = new AlertDialog[1];
    LinearLayout actions = new LinearLayout(this);
    actions.setOrientation(LinearLayout.HORIZONTAL);
    actions.setPadding(0, dp(8), 0, 0);
    LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(0, dp(42), 1f);
    al.rightMargin = dp(4);

    Button approveAll = new Button(this);
    approveAll.setAllCaps(false);
    approveAll.setText("Setujui semua");
    approveAll.setTextSize(12);
    approveAll.setOnClickListener(v -> {
      if (ref[0] != null) ref[0].dismiss();
      approveAllPending();
    });
    actions.addView(approveAll, al);

    Button syncAll = new Button(this);
    syncAll.setAllCaps(false);
    syncAll.setText("Cek semua akun");
    syncAll.setTextSize(12);
    syncAll.setOnClickListener(v -> {
      if (ref[0] != null) ref[0].dismiss();
      syncAllNotifications();
    });
    actions.addView(syncAll, al);

    Button clear = new Button(this);
    clear.setAllCaps(false);
    clear.setText("Bersihkan");
    clear.setTextSize(12);
    clear.setOnClickListener(v -> {
      for (int i = 0; i < accounts.length(); i++) {
        JSONObject a = accounts.optJSONObject(i);
        if (a != null) notifStore.clearAccount(a.optInt("id"));
      }
      updateNotifBadge();
      if (ref[0] != null) ref[0].dismiss();
      Toast.makeText(this, "Daftar notif dibersihkan", Toast.LENGTH_SHORT).show();
    });
    actions.addView(clear, al);
    box.addView(actions, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    ref[0] = new AlertDialog.Builder(this)
        .setTitle("Notifikasi — " + total + " tertunda")
        .setView(box)
        .setNegativeButton("Tutup", null)
        .show();
  }

  private void approveAllPending() {
    if (automating) return;
    final List<Integer> targets = new ArrayList<>();
    final List<String> urls = new ArrayList<>();
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      int id = a.optInt("id");
      JSONArray items = notifStore.list(id);
      if (items.length() == 0) continue;
      String url = "";
      for (int j = 0; j < items.length(); j++) {
        JSONObject it = items.optJSONObject(j);
        if (it == null) continue;
        String u = it.optString("url", "");
        if (isMuseUrl(u)) {
          url = u;
          break;
        }
      }
      targets.add(id);
      urls.add(url);
    }
    if (targets.isEmpty()) {
      Toast.makeText(this, "Tidak ada permintaan tertunda", Toast.LENGTH_SHORT).show();
      return;
    }
    final int backId = activeId;
    final String backUrl = web.getUrl() == null ? HOME : web.getUrl();
    beginAutomation("Menyetujui 0/" + targets.size() + " akun...");
    saveState(backId, () -> runApprove(targets, urls, 0, backId, backUrl, new int[]{0}));
  }

  private void runApprove(final List<Integer> targets, final List<String> urls, final int index,
                          final int backId, final String backUrl, final int[] approved) {
    if (index >= targets.size()) {
      String msg = approved[0] > 0
          ? "Selesai: " + approved[0] + " akun disetujui"
          : "Tidak ada tombol persetujuan yang ditemukan";
      finishAutomation(backId, backUrl, msg);
      return;
    }
    final int id = targets.get(index);
    JSONObject acc = findAccount(id);
    setTaskStatus(true, "Menyetujui " + mentionLabel(acc) + " (" + (index + 1) + "/" + targets.size() + ")");
    activateSession(id);
    String url = urls.get(index);
    if (url == null || url.isEmpty()) url = HOME;
    awaitPageLoad(() -> ui.postDelayed(() -> {
      if (web == null) {
        runApprove(targets, urls, index + 1, backId, backUrl, approved);
        return;
      }
      web.evaluateJavascript(Scripts.approve(), value -> ui.postDelayed(() -> {
        int clicked = parseIntOrZero(value);
        if (clicked > 0) {
          notifStore.clearAccount(id);
          updateNotifBadge();
          approved[0]++;
        }
        saveCookies(id);
        runApprove(targets, urls, index + 1, backId, backUrl, approved);
      }, 1900));
    }, 1200));
    web.loadUrl(url);
  }

  private void syncAllNotifications() {
    if (automating) return;
    final List<Integer> ids = new ArrayList<>();
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a != null) ids.add(a.optInt("id"));
    }
    if (ids.isEmpty()) return;
    final int backId = activeId;
    final String backUrl = web.getUrl() == null ? HOME : web.getUrl();
    beginAutomation("Cek notif 0/" + ids.size() + " akun...");
    saveState(backId, () -> runSync(ids, 0, backId, backUrl));
  }

  private void runSync(final List<Integer> ids, final int index, final int backId, final String backUrl) {
    if (index >= ids.size()) {
      int n = notifStore.total();
      finishAutomation(backId, backUrl,
          n > 0 ? ("Selesai: " + n + " permintaan tertunda") : "Selesai: tidak ada permintaan tertunda");
      return;
    }
    final int id = ids.get(index);
    JSONObject acc = findAccount(id);
    setTaskStatus(true, "Cek notif " + mentionLabel(acc) + " (" + (index + 1) + "/" + ids.size() + ")");
    activateSession(id);
    awaitPageLoad(() -> ui.postDelayed(
        () -> scanPage(0, true, () -> {
          saveCookies(id);
          runSync(ids, index + 1, backId, backUrl);
        }), 1200));
    web.loadUrl(HOME);
  }

  /* ---------- Unified group chat ---------- */

  private String mentionLabel(JSONObject acc) {
    int id = acc == null ? 0 : acc.optInt("id", 0);
    String name = acc == null ? "" : acc.optString("name", "");
    String compact = name.replaceAll("[^A-Za-z0-9]", "").toLowerCase();
    if (compact.isEmpty()) compact = "akun" + id;
    return "@" + compact;
  }

  private void buildGroupPanel(FrameLayout screen) {
    groupPanel = new LinearLayout(this);
    groupPanel.setOrientation(LinearLayout.VERTICAL);
    groupPanel.setBackgroundColor(Color.parseColor("#0f1016"));
    groupPanel.setClickable(true);
    groupPanel.setVisibility(View.GONE);

    LinearLayout head = new LinearLayout(this);
    head.setOrientation(LinearLayout.HORIZONTAL);
    head.setGravity(Gravity.CENTER_VERTICAL);
    head.setBackgroundColor(Color.parseColor("#171923"));
    head.setPadding(dp(6), dp(4), dp(6), dp(4));

    Button back = new Button(this);
    back.setAllCaps(false);
    back.setText("Kembali");
    back.setTextColor(Color.parseColor("#e7e9f3"));
    back.setBackgroundColor(Color.parseColor("#1e2130"));
    back.setOnClickListener(v -> closeGroupPanel());
    head.addView(back, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));

    TextView title = new TextView(this);
    title.setText("Grup");
    title.setTextColor(Color.parseColor("#e7e9f3"));
    title.setTextSize(16);
    title.setPadding(dp(10), 0, 0, 0);
    head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    Button partBtn = new Button(this);
    partBtn.setAllCaps(false);
    partBtn.setText("Peserta");
    partBtn.setTextColor(Color.parseColor("#0f1016"));
    partBtn.setBackgroundColor(Color.parseColor("#6c8cff"));
    partBtn.setOnClickListener(v -> showParticipantPicker());
    head.addView(partBtn, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
    groupPanel.addView(head, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

    groupPartLabel = new TextView(this);
    groupPartLabel.setTextColor(Color.parseColor("#9aa4c7"));
    groupPartLabel.setTextSize(12);
    groupPartLabel.setPadding(dp(10), dp(6), dp(10), dp(6));
    groupPanel.addView(groupPartLabel, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    groupScroll = new ScrollView(this);
    groupMessages = new LinearLayout(this);
    groupMessages.setOrientation(LinearLayout.VERTICAL);
    groupMessages.setPadding(dp(8), dp(4), dp(8), dp(8));
    groupScroll.addView(groupMessages, new ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    groupPanel.addView(groupScroll, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    groupStatus = new TextView(this);
    groupStatus.setTextColor(Color.parseColor("#c9d1ff"));
    groupStatus.setTextSize(12);
    groupStatus.setPadding(dp(10), dp(4), dp(10), dp(4));
    groupStatus.setVisibility(View.GONE);
    groupPanel.addView(groupStatus, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    LinearLayout inputRow = new LinearLayout(this);
    inputRow.setOrientation(LinearLayout.HORIZONTAL);
    inputRow.setGravity(Gravity.CENTER_VERTICAL);
    inputRow.setBackgroundColor(Color.parseColor("#171923"));
    inputRow.setPadding(dp(8), dp(6), dp(8), dp(6));

    groupInput = new EditText(this);
    groupInput.setHint("Pesan... @akun1 untuk pilih akun");
    groupInput.setHintTextColor(Color.parseColor("#6f7899"));
    groupInput.setTextColor(Color.parseColor("#e7e9f3"));
    groupInput.setTextSize(14);
    groupInput.setMaxLines(4);
    groupInput.setInputType(InputType.TYPE_CLASS_TEXT
        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
        | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    inputRow.addView(groupInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    groupSend = new Button(this);
    groupSend.setAllCaps(false);
    groupSend.setText("Kirim");
    groupSend.setTextColor(Color.parseColor("#0f1016"));
    groupSend.setBackgroundColor(Color.parseColor("#6c8cff"));
    groupSend.setOnClickListener(v -> sendGroupMessage());
    LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
    sendLp.leftMargin = dp(6);
    inputRow.addView(groupSend, sendLp);
    groupPanel.addView(inputRow, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    screen.addView(groupPanel, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
  }

  private void openGroupPanel() {
    if (groupPanel == null) return;
    groupPanel.setVisibility(View.VISIBLE);
    refreshParticipantLabel();
    renderGroupMessages();
  }

  private void closeGroupPanel() {
    if (groupSending) {
      Toast.makeText(this, "Tunggu balasan grup selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    if (groupPanel != null) groupPanel.setVisibility(View.GONE);
  }

  private List<Integer> getParticipantIds() {
    List<Integer> ids = new ArrayList<>();
    String raw = prefs.getString("group_parts", null);
    if (raw == null) {
      for (int i = 0; i < accounts.length(); i++) {
        JSONObject a = accounts.optJSONObject(i);
        if (a != null) ids.add(a.optInt("id"));
      }
      return ids;
    }
    try {
      JSONArray arr = new JSONArray(raw);
      for (int i = 0; i < accounts.length(); i++) {
        JSONObject a = accounts.optJSONObject(i);
        if (a == null) continue;
        int id = a.optInt("id");
        for (int j = 0; j < arr.length(); j++) {
          if (arr.optInt(j) == id) {
            ids.add(id);
            break;
          }
        }
      }
    } catch (Exception ignored) {
    }
    return ids;
  }

  private void refreshParticipantLabel() {
    if (groupPartLabel == null) return;
    List<Integer> ids = getParticipantIds();
    StringBuilder sb = new StringBuilder("Peserta: ");
    if (ids.isEmpty()) {
      sb.append("(belum ada)");
    } else {
      for (int i = 0; i < ids.size(); i++) {
        JSONObject a = findAccount(ids.get(i));
        if (i > 0) sb.append(' ');
        sb.append(mentionLabel(a));
      }
    }
    groupPartLabel.setText(sb.toString());
  }

  private void showParticipantPicker() {
    final List<Integer> ids = new ArrayList<>();
    List<String> names = new ArrayList<>();
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      ids.add(a.optInt("id"));
      names.add(mentionLabel(a) + " — " + a.optString("name", "Akun"));
    }
    if (ids.isEmpty()) return;
    List<Integer> current = getParticipantIds();
    boolean[] checked = new boolean[ids.size()];
    for (int i = 0; i < ids.size(); i++) checked[i] = current.contains(ids.get(i));
    new AlertDialog.Builder(this)
        .setTitle("Peserta grup")
        .setMultiChoiceItems(names.toArray(new String[0]), checked,
            (d, which, isChecked) -> checked[which] = isChecked)
        .setPositiveButton("Simpan", (d, w) -> {
          JSONArray arr = new JSONArray();
          for (int i = 0; i < ids.size(); i++) {
            if (checked[i]) arr.put(ids.get(i));
          }
          if (arr.length() == 0) {
            Toast.makeText(this, "Pilih minimal satu akun", Toast.LENGTH_SHORT).show();
            return;
          }
          prefs.edit().putString("group_parts", arr.toString()).apply();
          refreshParticipantLabel();
        })
        .setNegativeButton("Batal", null)
        .show();
  }

  private JSONArray loadGroupMessages() {
    try {
      return new JSONArray(prefs.getString("group_msgs", "[]"));
    } catch (Exception e) {
      return new JSONArray();
    }
  }

  private void renderGroupMessages() {
    if (groupMessages == null) return;
    groupMessages.removeAllViews();
    JSONArray arr = loadGroupMessages();
    for (int i = 0; i < arr.length(); i++) {
      JSONObject m = arr.optJSONObject(i);
      if (m == null) continue;
      groupMessages.addView(groupMessageView(m));
    }
    scrollGroupToBottom();
  }

  private TextView groupMessageView(JSONObject m) {
    boolean me = "me".equals(m.optString("who", ""));
    String label;
    if (me) {
      label = "Saya";
    } else {
      JSONObject a = findAccount(m.optInt("id"));
      label = a != null ? mentionLabel(a) : "@akun" + m.optInt("id");
    }
    TextView tv = new TextView(this);
    tv.setText(label + "\n" + m.optString("text", ""));
    tv.setTextSize(14);
    tv.setTextColor(Color.parseColor("#e7e9f3"));
    tv.setTextIsSelectable(true);
    tv.setPadding(dp(10), dp(8), dp(10), dp(8));
    tv.setBackgroundColor(Color.parseColor(me ? "#24304a" : "#1e2130"));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(6);
    tv.setLayoutParams(lp);
    return tv;
  }

  private void appendGroupMessage(String who, int accountId, String text) {
    JSONArray arr = loadGroupMessages();
    JSONObject saved = null;
    try {
      JSONObject m = new JSONObject();
      m.put("who", who);
      m.put("id", accountId);
      m.put("text", text == null ? "" : text);
      m.put("ts", System.currentTimeMillis());
      arr.put(m);
      if (arr.length() > 100) {
        JSONArray cut = new JSONArray();
        for (int i = arr.length() - 100; i < arr.length(); i++) cut.put(arr.opt(i));
        arr = cut;
      }
      prefs.edit().putString("group_msgs", arr.toString()).apply();
      saved = m;
    } catch (Exception ignored) {
    }
    if (groupMessages != null && saved != null) {
      groupMessages.addView(groupMessageView(saved));
      scrollGroupToBottom();
    }
  }

  private void scrollGroupToBottom() {
    if (groupScroll == null) return;
    groupScroll.post(() -> groupScroll.fullScroll(View.FOCUS_DOWN));
  }

  private void setGroupStatus(String msg) {
    if (groupStatus == null) return;
    if (msg == null || msg.isEmpty()) {
      groupStatus.setVisibility(View.GONE);
    } else {
      groupStatus.setVisibility(View.VISIBLE);
      groupStatus.setText(msg);
    }
  }

  private void sendGroupMessage() {
    if (groupSending || automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    String raw = groupInput.getText().toString().trim();
    if (raw.isEmpty()) return;
    List<Integer> participants = getParticipantIds();
    if (participants.isEmpty()) {
      Toast.makeText(this, "Pilih peserta dulu", Toast.LENGTH_SHORT).show();
      return;
    }

    // Mentions override the participant selection; tokens are stripped before
    // the text is sent so each account gets the plain message.
    List<Integer> mentioned = new ArrayList<>();
    String outgoing = raw;
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      String token = mentionLabel(a);
      Pattern p = Pattern.compile("(?i)(?<![A-Za-z0-9_@])" + Pattern.quote(token) + "(?![A-Za-z0-9_])");
      Matcher m = p.matcher(outgoing);
      if (m.find()) {
        if (!mentioned.contains(a.optInt("id"))) mentioned.add(a.optInt("id"));
        outgoing = m.replaceAll(" ");
      }
    }
    outgoing = outgoing.replaceAll("\\s+", " ").trim();
    if (outgoing.isEmpty()) outgoing = raw;

    final List<Integer> targets = new ArrayList<>();
    if (!mentioned.isEmpty()) {
      for (int i = 0; i < accounts.length(); i++) {
        JSONObject a = accounts.optJSONObject(i);
        if (a != null && mentioned.contains(a.optInt("id"))) targets.add(a.optInt("id"));
      }
    } else {
      targets.addAll(participants);
    }
    if (targets.isEmpty()) return;

    appendGroupMessage("me", 0, raw);
    groupInput.setText("");
    groupSend.setEnabled(false);
    groupSending = true;

    final int backId = activeId;
    final String backUrl = web.getUrl() == null ? HOME : web.getUrl();
    final String outText = outgoing;
    beginAutomation("Grup: menyiapkan...");
    requestGroupStart(targets, outText, backId, backUrl);
  }

  private void requestGroupStart(final List<Integer> targets, final String text,
                                 final int backId, final String backUrl) {
    saveState(backId, () -> runGroupSend(targets, 0, text, backId, backUrl));
  }

  private void runGroupSend(final List<Integer> targets, final int index, final String text,
                            final int backId, final String backUrl) {
    if (index >= targets.size()) {
      groupSending = false;
      groupSend.setEnabled(true);
      setGroupStatus("");
      finishAutomation(backId, backUrl, "Grup selesai");
      return;
    }
    final int id = targets.get(index);
    setGroupStatus("Mengirim ke " + mentionLabel(findAccount(id))
        + " (" + (index + 1) + "/" + targets.size() + ")...");
    activateSession(id);
    awaitPageLoad(() -> ui.postDelayed(() -> {
      if (web == null) {
        appendGroupMessage("acc", id, "(WebView tidak siap)");
        runGroupSend(targets, index + 1, text, backId, backUrl);
        return;
      }
      web.evaluateJavascript(Scripts.send(text), value -> {
        boolean ok = false;
        try {
          ok = new JSONObject(value).optBoolean("ok", false);
        } catch (Exception ignored) {
        }
        if (!ok) {
          appendGroupMessage("acc", id, "(gagal mengirim pesan)");
          runGroupSend(targets, index + 1, text, backId, backUrl);
          return;
        }
        pollGroupReply(id, text, 0, "", () -> runGroupSend(targets, index + 1, text, backId, backUrl));
      });
    }, 1500));
    web.loadUrl(HOME);
  }

  private void pollGroupReply(final int id, final String userText, final int attempt,
                              final String last, final Runnable done) {
    if (web == null || attempt > 110) {
      String out = last.isEmpty() ? "(tidak ada balasan)" : last;
      appendGroupMessage("acc", id, out);
      if (web != null) saveCookies(id);
      done.run();
      return;
    }
    web.evaluateJavascript(Scripts.poll(userText), value -> {
      boolean finished = false;
      String reply = last;
      try {
        JSONObject o = new JSONObject(value);
        String t = o.optString("text", "");
        if (!t.isEmpty()) reply = t;
        finished = o.optBoolean("done", false);
      } catch (Exception ignored) {
      }
      if (finished) {
        appendGroupMessage("acc", id, reply);
        saveCookies(id);
        done.run();
        return;
      }
      final String fLast = reply;
      ui.postDelayed(() -> pollGroupReply(id, userText, attempt + 1, fLast, done), 800);
    });
  }

  /* ---------- Accounts ---------- */

  private void loadAccounts() {
    accounts = new JSONArray();
    try {
      accounts = new JSONArray(prefs.getString("accounts", "[]"));
    } catch (Exception ignored) {
    }
    if (accounts.length() == 0) {
      try {
        JSONObject a = new JSONObject();
        a.put("id", 1);
        a.put("name", "Akun 1");
        accounts.put(a);
        prefs.edit().putString("accounts", accounts.toString()).putInt("active", 1).apply();
      } catch (Exception ignored) {
      }
    }
  }

  private void saveAccounts() {
    prefs.edit().putString("accounts", accounts.toString()).apply();
  }

  private JSONObject findAccount(int id) {
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a != null && a.optInt("id") == id) return a;
    }
    return null;
  }

  private int nextAccountId() {
    int max = 0;
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a != null) max = Math.max(max, a.optInt("id", 0));
    }
    return max + 1;
  }

  private void showAccounts() {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    List<String> names = new ArrayList<>();
    final List<Integer> ids = new ArrayList<>();
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      int id = a.optInt("id");
      names.add((id == activeId ? "\u2713 " : "") + a.optString("name", "Akun"));
      ids.add(id);
    }
    String[] items = names.toArray(new String[0]);
    new AlertDialog.Builder(this)
        .setTitle("Akun")
        .setItems(items, (d, which) -> {
          int id = ids.get(which);
          if (id != activeId) switchTo(id);
        })
        .setPositiveButton("Akun baru", (d, w) -> promptNewAccount())
        .setNeutralButton("Hapus akun ini", (d, w) -> confirmDeleteAccount())
        .setNegativeButton("Tutup", null)
        .show();
  }

  private void promptNewAccount() {
    final EditText input = new EditText(this);
    input.setInputType(InputType.TYPE_CLASS_TEXT);
    input.setHint("Nama akun");
    new AlertDialog.Builder(this)
        .setTitle("Akun baru")
        .setView(input)
        .setPositiveButton("Buat", (d, w) -> {
          String name = input.getText().toString().trim();
          int id = nextAccountId();
          if (name.isEmpty()) name = "Akun " + id;
          try {
            JSONObject a = new JSONObject();
            a.put("id", id);
            a.put("name", name);
            accounts.put(a);
            saveAccounts();
          } catch (Exception ignored) {
          }
          showAccounts();
        })
        .setNegativeButton("Batal", null)
        .show();
  }

  private void confirmDeleteAccount() {
    if (accounts.length() <= 1) {
      Toast.makeText(this, "Minimal satu akun", Toast.LENGTH_SHORT).show();
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle("Hapus akun ini?")
        .setMessage("Cookie dan sesi akun ini ikut terhapus.")
        .setPositiveButton("Hapus", (d, w) -> {
          int removeId = activeId;
          JSONArray left = new JSONArray();
          for (int i = 0; i < accounts.length(); i++) {
            JSONObject a = accounts.optJSONObject(i);
            if (a != null && a.optInt("id") != removeId) left.put(a);
          }
          accounts = left;
          saveAccounts();
          prefs.edit().remove("cookies_" + removeId).remove("ls_" + removeId).apply();
          notifStore.clearAccount(removeId);
          updateNotifBadge();
          JSONObject first = accounts.optJSONObject(0);
          activeId = first == null ? 1 : first.optInt("id", 1);
          prefs.edit().putInt("active", activeId).apply();
          restoreCookies(activeId);
          pendingLs = prefs.getString("ls_" + activeId, null);
          updateAccountLabel();
          web.loadUrl(HOME);
        })
        .setNegativeButton("Batal", null)
        .show();
  }

  private void switchTo(int id) {
    if (automating) return;
    saveState(activeId, () -> {
      activeId = id;
      prefs.edit().putInt("active", activeId).apply();
      restoreCookies(activeId);
      pendingLs = prefs.getString("ls_" + activeId, null);
      updateAccountLabel();
      web.loadUrl(HOME);
    });
  }

  /* ---------- Cookie / localStorage snapshots ---------- */

  private void saveState(int id, Runnable done) {
    saveCookies(id);
    try {
      web.evaluateJavascript(
          "(function(){try{return JSON.stringify(localStorage)}catch(e){return '{}'}})()",
          value -> {
            try {
              String raw = new JSONObject("{\"v\":" + value + "}").getString("v");
              prefs.edit().putString("ls_" + id, raw).apply();
            } catch (Exception ignored) {
            }
            if (done != null) done.run();
          });
    } catch (Exception e) {
      if (done != null) done.run();
    }
  }

  private void saveCookies(int id) {
    CookieManager cm = CookieManager.getInstance();
    try {
      JSONObject jar = new JSONObject();
      for (String url : COOKIE_HOSTS) {
        String c = cm.getCookie(url);
        if (c != null && !c.isEmpty()) jar.put(url, c);
      }
      prefs.edit().putString("cookies_" + id, jar.toString()).apply();
      cm.flush();
    } catch (Exception ignored) {
    }
  }

  private void restoreCookies(int id) {
    CookieManager cm = CookieManager.getInstance();
    cm.setAcceptCookie(true);
    cm.removeAllCookies(null);
    cm.flush();
    String raw = prefs.getString("cookies_" + id, null);
    if (raw == null) return;
    try {
      JSONObject jar = new JSONObject(raw);
      Iterator<String> keys = jar.keys();
      while (keys.hasNext()) {
        String url = keys.next();
        String value = jar.optString(url, "");
        for (String part : value.split("; ")) {
          int eq = part.indexOf('=');
          if (eq > 0) cm.setCookie(url, part);
        }
      }
      cm.flush();
    } catch (Exception ignored) {
    }
  }

  private void restoreLocalStorageOnce() {
    if (pendingLs == null) return;
    final String seed = pendingLs;
    pendingLs = null;
    try {
      String js = "(function(){try{var d=" + seed
          + ";var c=false;for(var k in d){if(!(k in localStorage)){localStorage.setItem(k,d[k]);c=true;}}return c;}catch(e){return false;}})()";
      web.evaluateJavascript(js, value -> {
        if ("true".equals(value)) {
          web.reload();
        }
      });
    } catch (Exception ignored) {
    }
  }

  /* ---------- Lifecycle ---------- */

  @Override
  public boolean onKeyDown(int keyCode, KeyEvent event) {
    if (keyCode == KeyEvent.KEYCODE_BACK && groupPanel != null
        && groupPanel.getVisibility() == View.VISIBLE) {
      if (!groupSending) {
        closeGroupPanel();
        return true;
      }
      Toast.makeText(this, "Tunggu balasan grup selesai", Toast.LENGTH_SHORT).show();
      return true;
    }
    if (keyCode == KeyEvent.KEYCODE_BACK && web != null && web.canGoBack()) {
      web.goBack();
      return true;
    }
    return super.onKeyDown(keyCode, event);
  }

  @Override
  protected void onPause() {
    if (web != null) {
      saveCookies(activeId);
      web.onPause();
      // Stops the renderer's timers while the app is not visible. Without this
      // the WebView keeps animating behind the launcher and eats frames.
      web.pauseTimers();
    }
    super.onPause();
  }

  @Override
  public void onTrimMemory(int level) {
    super.onTrimMemory(level);
    if (level >= TRIM_MEMORY_RUNNING_LOW && web != null) {
      web.clearCache(false);
    }
  }

  @Override
  protected void onDestroy() {
    dropTempPopup();
    if (web != null) {
      saveCookies(activeId);
      web.removeAllViews();
      web.destroy();
      web = null;
    }
    super.onDestroy();
  }
}
