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
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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

    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    top.setGravity(Gravity.CENTER_VERTICAL);
    top.setBackgroundColor(Color.parseColor("#171923"));
    int pad = dp(8);
    top.setPadding(pad, pad, pad, pad);

    accountBtn = new Button(this);
    accountBtn.setAllCaps(false);
    accountBtn.setText("Akun");
    accountBtn.setTextColor(Color.parseColor("#e7e9f3"));
    accountBtn.setBackgroundColor(Color.parseColor("#1e2130"));
    accountBtn.setOnClickListener(v -> showAccounts());
    top.addView(accountBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));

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
    updateLp.rightMargin = dp(6);
    top.addView(updateBtn, updateLp);

    Button reload = new Button(this);
    reload.setAllCaps(false);
    reload.setText("Reload");
    reload.setTextColor(Color.parseColor("#e7e9f3"));
    reload.setBackgroundColor(Color.parseColor("#1e2130"));
    reload.setOnClickListener(v -> {
      if (web != null) web.reload();
    });
    top.addView(reload, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
    root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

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

    setContentView(root);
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
