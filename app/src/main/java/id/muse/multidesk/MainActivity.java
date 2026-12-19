package id.muse.multidesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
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
import android.widget.CheckBox;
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
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// One WebView, one account at a time. An account's cookie jar is snapshotted
// into SharedPreferences on switch and restored before the page loads, so each
// profile keeps its own muse session (`hatch_sess`) without needing separate
// browser processes. That is what keeps the app usable with a dozen accounts on
// a 2 GB 32-bit phone: exactly one renderer, never one per account.
//
// Every navigation, popup and sign-in page stays inside the single WebView.
// Nothing is ever handed to Chrome or a native browser, so opening the app
// never kicks the user out to another app.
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

  // Runs before the page's own scripts see window.open. Every URL is routed to
  // the main WebView bridge; a lightweight fake popup is returned so OAuth code
  // that does `w = window.open('about:blank'); w.location = '...'` still works
  // without leaving the app for Chrome or a native browser.
  private static final String HOOK_JS =
      "(function(){"
      + "if(window.__museHooked)return;window.__museHooked=true;"
      + "function fake(){"
      + "  var t={closed:false,opener:window};"
      + "  function go(u){if(u&&!/^(about|javascript|data):/i.test(String(u))){t.closed=true;try{MuseBridge.open(String(u));}catch(e){}}}"
      + "  try{Object.defineProperty(t,'location',{"
      + "    get:function(){return {href:'about:blank',assign:go,replace:go,reload:function(){}};},"
      + "    set:function(v){go(v);}"
      + "  });}catch(e){t.location={};}"
      + "  try{t.location.assign=go;t.location.replace=go;t.location.reload=function(){};}catch(e){}"
      + "  t.close=function(){t.closed=true;};t.focus=function(){};t.blur=function(){};"
      + "  t.postMessage=function(m,o){try{window.postMessage(m,o||'*');}catch(e){}};"
      + "  return t;"
      + "}"
      + "window.open=function(u){"
      + "  if(u&&!/^(about|javascript|data):/i.test(String(u))){try{MuseBridge.open(String(u));}catch(e){}}"
      + "  return fake();"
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

  private String pendingLs;
  private WebView popup;
  private MediaDownloader media;
  private MediaIndex mediaIndex;
  private FrameLayout downloadPanel;
  private LinearLayout downloadList;
  private LinearLayout downloadFilterRow;
  private TextView downloadSummary;
  private Button dlSelectedBtn;
  private Button dlAllBtn;
  private Button downloadBtn;
  private int downloadFilter;
  private boolean reopenDownloads;
  private final Set<String> mediaChecked = new HashSet<>();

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
  private TextView groupStatus;
  private boolean groupSending;

  private static final int C_BG = 0xFF0F1016;
  private static final int C_PANEL = 0xFF171923;
  private static final int C_PANEL2 = 0xFF1E2130;
  private static final int C_NAV = 0xFF11141C;
  private static final int C_LINE = 0xFF2A2E40;
  private static final int C_TEXT = 0xFFE7E9F3;
  private static final int C_MUTED = 0xFF8B90A8;
  private static final int C_ACCENT = 0xFF6EB4FF;
  private static final int C_ACCENT_PRESSED = 0xFF5AA5F0;
  private static final int C_ACCENT_DARK = 0xFF04121F;
  private static final int C_DANGER = 0xFFFF6B6B;
  private static final int C_PRESSED = 0xFF2A2F44;
  private static final int C_DISABLED_BG = 0xFF1B1E2A;
  private static final int C_DISABLED_TEXT = 0xFF6B7188;
  private static final int C_HINT = 0xFF8B90A8;
  // Android touch target floor: 48dp. Every tappable control below uses it.
  private static final int TOUCH = 48;
  private static final long UPDATE_POLL_MS = 10L * 60L * 1000L;
  private static final long UPDATE_RESUME_GAP_MS = 60L * 1000L;

  private LinearLayout accountChip;
  private TextView accountAvatar;
  private TextView accountNameView;
  private LinearLayout updateBanner;
  private TextView updateText;
  private Button reloadBtn;
  private FrameLayout accountPanel;
  private LinearLayout accountList;
  private FrameLayout notifPanel;
  private LinearLayout notifList;
  private TextView notifSummary;
  private LinearLayout groupPartRow;

  // Auto-update state: the app polls the GitHub release feed and, when a newer
  // tag than its own versionName is published there, offers the release APK.
  private String latestTag;
  private String latestApkUrl;
  private boolean checkingUpdate;
  private boolean downloadingUpdate;
  private boolean waitingInstallPermission;
  private boolean resumed;
  private String autoInstallTag;
  private long lastUpdateCheck;
  private final Runnable updatePoll = new Runnable() {
    @Override
    public void run() {
      if (!resumed) return;
      checkUpdate(true);
      ui.removeCallbacks(this);
      ui.postDelayed(this, UPDATE_POLL_MS);
    }
  };

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    getWindow().setStatusBarColor(C_PANEL);
    getWindow().setNavigationBarColor(C_NAV);
    prefs = getSharedPreferences("muse_multidesk", MODE_PRIVATE);
    notifStore = new NotifStore(prefs);
    mediaIndex = new MediaIndex(prefs);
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
    ui.postDelayed(() -> {
      checkUpdate(true);
      if (resumed) {
        ui.removeCallbacks(updatePoll);
        ui.postDelayed(updatePoll, UPDATE_POLL_MS);
      }
    }, 1200);
  }

  /* ---------- UI ---------- */

  private GradientDrawable bg(int color, int radiusDp) {
    GradientDrawable g = new GradientDrawable();
    g.setColor(color);
    g.setCornerRadius(dp(radiusDp));
    return g;
  }

  private GradientDrawable bgStroke(int color, int radiusDp, int strokeColor, int strokeDp) {
    GradientDrawable g = bg(color, radiusDp);
    g.setStroke(dp(strokeDp), strokeColor);
    return g;
  }

  private GradientDrawable circle(int color) {
    GradientDrawable g = new GradientDrawable();
    g.setShape(GradientDrawable.OVAL);
    g.setColor(color);
    return g;
  }

  private TextView label(String text, int color, int sizeSp, boolean bold) {
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextColor(color);
    tv.setTextSize(sizeSp);
    if (bold) tv.setTypeface(null, Typeface.BOLD);
    return tv;
  }

  private Drawable buttonBg(int normal, int pressed, int disabled, int radiusDp) {
    StateListDrawable states = new StateListDrawable();
    states.addState(new int[]{-android.R.attr.state_enabled}, bg(disabled, radiusDp));
    states.addState(new int[]{android.R.attr.state_pressed}, bg(pressed, radiusDp));
    states.addState(new int[]{}, bg(normal, radiusDp));
    GradientDrawable mask = new GradientDrawable();
    mask.setCornerRadius(dp(radiusDp));
    mask.setColor(0xFFFFFFFF);
    return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), states, mask);
  }

  private void rippleForeground(View v, int radiusDp) {
    GradientDrawable mask = new GradientDrawable();
    mask.setCornerRadius(dp(radiusDp));
    mask.setColor(0xFFFFFFFF);
    v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x2EFFFFFF), null, mask));
  }

  // Rounded pill with ripple feedback and distinct pressed/disabled states.
  private Button pillButton(String text, boolean primary, int sizeSp) {
    Button b = new Button(this);
    b.setAllCaps(false);
    b.setText(text);
    b.setTextSize(sizeSp);
    b.setTextColor(new ColorStateList(
        new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
        primary ? new int[]{C_DISABLED_TEXT, C_ACCENT_DARK}
                : new int[]{C_DISABLED_TEXT, C_TEXT}));
    b.setBackground(primary
        ? buttonBg(C_ACCENT, C_ACCENT_PRESSED, C_DISABLED_BG, 12)
        : buttonBg(C_PANEL2, C_PRESSED, C_DISABLED_BG, 12));
    b.setPadding(dp(14), 0, dp(14), 0);
    b.setMinWidth(0);
    b.setMinimumWidth(0);
    b.setMinHeight(0);
    b.setMinimumHeight(0);
    b.setStateListAnimator(null);
    return b;
  }

  private void buildUi() {
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(C_BG);

    // Top bar: brand + active account chip on the left, quick reload on the right.
    LinearLayout top = new LinearLayout(this);
    top.setOrientation(LinearLayout.HORIZONTAL);
    top.setGravity(Gravity.CENTER_VERTICAL);
    top.setBackgroundColor(C_PANEL);
    top.setPadding(dp(12), dp(6), dp(8), dp(6));

    View dot = new View(this);
    dot.setBackground(circle(C_ACCENT));
    top.addView(dot, new LinearLayout.LayoutParams(dp(9), dp(9)));

    TextView brand = label("Muse", C_TEXT, 17, true);
    LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    brandLp.leftMargin = dp(8);
    top.addView(brand, brandLp);

    accountChip = new LinearLayout(this);
    accountChip.setOrientation(LinearLayout.HORIZONTAL);
    accountChip.setGravity(Gravity.CENTER_VERTICAL);
    accountChip.setBackground(bg(C_PANEL2, 24));
    accountChip.setPadding(dp(4), dp(4), dp(14), dp(4));
    accountChip.setClickable(true);
    accountChip.setOnClickListener(v -> openAccountPanel());
    rippleForeground(accountChip, 24);

    accountAvatar = new TextView(this);
    accountAvatar.setGravity(Gravity.CENTER);
    accountAvatar.setTextColor(C_ACCENT_DARK);
    accountAvatar.setTextSize(11);
    accountAvatar.setTypeface(null, Typeface.BOLD);
    accountAvatar.setBackground(circle(C_ACCENT));
    accountChip.addView(accountAvatar, new LinearLayout.LayoutParams(dp(28), dp(28)));

    accountNameView = label("Akun", C_TEXT, 13, true);
    accountNameView.setSingleLine(true);
    accountNameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
    accountNameView.setMaxWidth(dp(110));
    LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    nameLp.leftMargin = dp(8);
    accountChip.addView(accountNameView, nameLp);

    LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH));
    chipLp.leftMargin = dp(14);
    top.addView(accountChip, chipLp);

    View spacer = new View(this);
    top.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

    reloadBtn = pillButton("Muat ulang", false, 12);
    reloadBtn.setOnClickListener(v -> {
      if (web != null) web.reload();
    });
    top.addView(reloadBtn, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH)));
    root.addView(top, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(60)));

    // Update strip (shown only when a newer GitHub release exists).
    updateBanner = new LinearLayout(this);
    updateBanner.setOrientation(LinearLayout.HORIZONTAL);
    updateBanner.setGravity(Gravity.CENTER_VERTICAL);
    updateBanner.setBackground(bgStroke(0xFF1B2436, 12, 0xFF2E4A6B, 1));
    updateBanner.setPadding(dp(12), dp(8), dp(8), dp(8));
    updateBanner.setVisibility(View.GONE);
    updateText = label("", 0xFFCFE6FF, 13, false);
    updateText.setLineSpacing(dp(2), 1f);
    updateBanner.addView(updateText, new LinearLayout.LayoutParams(0,
        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    updateBtn = pillButton("Unduh", true, 12);
    updateBtn.setOnClickListener(v -> onUpdateButton());
    LinearLayout.LayoutParams ubLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH));
    ubLp.leftMargin = dp(8);
    updateBanner.addView(updateBtn, ubLp);
    Button laterBtn = pillButton("Tutup", false, 12);
    laterBtn.setOnClickListener(v -> updateBanner.setVisibility(View.GONE));
    LinearLayout.LayoutParams laterLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH));
    laterLp.leftMargin = dp(8);
    updateBanner.addView(laterBtn, laterLp);
    LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    bannerLp.setMargins(dp(12), dp(8), dp(12), dp(8));
    root.addView(updateBanner, bannerLp);

    taskStatus = label("", 0xFFC9D1FF, 12, false);
    taskStatus.setBackgroundColor(C_PANEL2);
    taskStatus.setPadding(dp(12), dp(8), dp(12), dp(8));
    taskStatus.setVisibility(View.GONE);
    root.addView(taskStatus, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    FrameLayout holder = new FrameLayout(this);
    web = new WebView(this);
    web.setBackgroundColor(C_BG);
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
        v.evaluateJavascript(HOOK_JS + ";" + Scripts.media(), null);
      }

      @Override
      public void onPageFinished(WebView v, String url) {
        v.evaluateJavascript(HOOK_JS + ";" + Scripts.media(), null);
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

    // Attachment links (Content-Disposition, blob previews) land here instead of
    // being dropped by the WebView.
    web.setDownloadListener((url, ua, contentDisposition, mime, len) ->
        handleMediaRequest(url, contentDisposition, mime));

    media = new MediaDownloader(this, ui, new MediaDownloader.Host() {
      @Override
      public String pageUrl() {
        return web == null ? HOME : web.getUrl();
      }

      @Override
      public String userAgent() {
        return web == null ? null : web.getSettings().getUserAgentString();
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
    // Some providers sniff the "; wv" / "Version/4.0" tokens and refuse the
    // embedded page outright; strip them so the WebView UA looks like mobile Chrome.
    String ua = s.getUserAgentString();
    if (ua != null) {
      String clean = ua.replace("; wv", "").replace("Version/4.0 ", "");
      if (!clean.equals(ua)) s.setUserAgentString(clean);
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

    // Bottom nav: thumb-reachable account switch, unified inbox, group chat, reload.
    LinearLayout nav = new LinearLayout(this);
    nav.setOrientation(LinearLayout.HORIZONTAL);
    nav.setBackgroundColor(C_NAV);
    nav.setPadding(dp(6), dp(6), dp(6), dp(10));

    accountBtn = pillButton("Akun", false, 12);
    accountBtn.setOnClickListener(v -> openAccountPanel());
    notifBtn = pillButton("Notif", false, 12);
    notifBtn.setOnClickListener(v -> openNotifPanel());
    groupBtn = pillButton("Grup", false, 12);
    groupBtn.setOnClickListener(v -> openGroupPanel());
    downloadBtn = pillButton("Unduh", false, 12);
    downloadBtn.setOnClickListener(v -> openDownloadPanel());
    Button navReload = pillButton("Muat", false, 12);
    navReload.setOnClickListener(v -> {
      if (web != null) web.reload();
    });

    LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, dp(TOUCH), 1f);
    nlp.leftMargin = dp(4);
    nlp.rightMargin = dp(4);
    nav.addView(accountBtn, new LinearLayout.LayoutParams(nlp));
    nav.addView(notifBtn, new LinearLayout.LayoutParams(nlp));
    nav.addView(groupBtn, new LinearLayout.LayoutParams(nlp));
    nav.addView(downloadBtn, new LinearLayout.LayoutParams(nlp));
    nav.addView(navReload, new LinearLayout.LayoutParams(nlp));
    root.addView(nav, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    FrameLayout screen = new FrameLayout(this);
    screen.addView(root, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    buildAccountPanel(screen);
    buildNotifPanel(screen);
    buildGroupPanel(screen);
    buildDownloadPanel(screen);
    setContentView(screen);
    updateNotifBadge();
    updateAccountLabel();
  }

  private int dp(int v) {
    return Math.round(v * getResources().getDisplayMetrics().density);
  }

  private void updateAccountLabel() {
    JSONObject acc = findAccount(activeId);
    String name = acc == null ? "Akun" : acc.optString("name", "Akun");
    if (accountNameView != null) accountNameView.setText(name);
    if (accountAvatar != null) {
      String compact = name.replaceAll("[^A-Za-z0-9]", "");
      accountAvatar.setText(compact.isEmpty() ? "?" : compact.substring(0, 1).toUpperCase());
    }
  }

  private LinearLayout panelHeader(String title, String actionText, View.OnClickListener action) {
    LinearLayout head = new LinearLayout(this);
    head.setOrientation(LinearLayout.HORIZONTAL);
    head.setGravity(Gravity.CENTER_VERTICAL);
    head.setBackgroundColor(C_PANEL);
    head.setPadding(dp(8), dp(8), dp(8), dp(8));

    Button back = pillButton("\u2039", false, 20);
    back.setContentDescription("Kembali");
    back.setPadding(dp(14), 0, dp(14), 0);
    back.setOnClickListener(v -> hidePanels());
    head.addView(back, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH)));

    TextView tv = label(title, C_TEXT, 17, true);
    LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0,
        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    titleLp.leftMargin = dp(10);
    head.addView(tv, titleLp);

    if (actionText != null && action != null) {
      Button act = pillButton(actionText, true, 12);
      act.setOnClickListener(action);
      head.addView(act, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH)));
    }
    return head;
  }

  private FrameLayout overlayPanel() {
    FrameLayout panel = new FrameLayout(this);
    panel.setBackgroundColor(C_BG);
    panel.setClickable(true);
    panel.setVisibility(View.GONE);
    return panel;
  }

  /* ---------- Account panel ---------- */

  private void buildAccountPanel(FrameLayout screen) {
    accountPanel = overlayPanel();
    LinearLayout wrap = new LinearLayout(this);
    wrap.setOrientation(LinearLayout.VERTICAL);
    wrap.setBackgroundColor(C_BG);
    wrap.addView(panelHeader("Akun", null, null), new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    ScrollView sv = new ScrollView(this);
    sv.setFillViewport(true);
    accountList = new LinearLayout(this);
    accountList.setOrientation(LinearLayout.VERTICAL);
    accountList.setPadding(dp(16), dp(12), dp(16), dp(16));
    sv.addView(accountList, new ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    wrap.addView(sv, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    TextView hint = label("Tiap akun punya sesi cookie sendiri. Pindah akun menyimpan sesi yang sedang aktif dulu.", C_MUTED, 12, false);
    hint.setGravity(Gravity.CENTER);
    hint.setPadding(dp(16), dp(8), dp(16), dp(16));
    wrap.addView(hint, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    accountPanel.addView(wrap, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    screen.addView(accountPanel, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
  }

  private void refreshAccountList() {
    if (accountList == null) return;
    accountList.removeAllViews();

    TextView intro = label("Pilih akun untuk berpindah", C_MUTED, 13, false);
    intro.setPadding(dp(2), dp(4), dp(2), dp(12));
    accountList.addView(intro, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    for (int i = 0; i < accounts.length(); i++) {
      final JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      final int id = a.optInt("id");
      final boolean active = id == activeId;
      String name = a.optString("name", "Akun");
      String compact = name.replaceAll("[^A-Za-z0-9]", "");

      LinearLayout card = new LinearLayout(this);
      card.setOrientation(LinearLayout.HORIZONTAL);
      card.setGravity(Gravity.CENTER_VERTICAL);
      card.setPadding(dp(12), dp(12), dp(12), dp(12));
      card.setBackground(bgStroke(active ? C_PANEL2 : C_PANEL, 14,
          active ? C_ACCENT : C_LINE, 1));
      card.setClickable(true);
      rippleForeground(card, 14);
      card.setOnClickListener(v -> {
        if (id == activeId) {
          hidePanels();
        } else {
          hidePanels();
          switchTo(id);
        }
      });

      TextView avatar = new TextView(this);
      avatar.setGravity(Gravity.CENTER);
      avatar.setText(compact.isEmpty() ? "?" : compact.substring(0, 1).toUpperCase());
      avatar.setTextSize(16);
      avatar.setTypeface(null, Typeface.BOLD);
      avatar.setTextColor(active ? C_ACCENT_DARK : C_TEXT);
      avatar.setBackground(circle(active ? C_ACCENT : C_PANEL2));
      card.addView(avatar, new LinearLayout.LayoutParams(dp(40), dp(40)));

      LinearLayout mid = new LinearLayout(this);
      mid.setOrientation(LinearLayout.VERTICAL);
      TextView nameView = label(name, C_TEXT, 15, true);
      nameView.setSingleLine(true);
      nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
      mid.addView(nameView, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      TextView tag = label(mentionLabel(a), C_MUTED, 12, false);
      LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      tagLp.topMargin = dp(2);
      mid.addView(tag, tagLp);
      LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(0,
          ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      midLp.leftMargin = dp(10);
      midLp.rightMargin = dp(8);
      card.addView(mid, midLp);

      if (active) {
        TextView badge = label("Aktif", C_ACCENT, 11, true);
        badge.setBackground(bgStroke(C_PANEL, 10, C_ACCENT, 1));
        badge.setPadding(dp(8), dp(3), dp(8), dp(3));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.rightMargin = dp(8);
        card.addView(badge, badgeLp);
      }

      Button del = pillButton("Hapus", false, 12);
      del.setTextColor(new ColorStateList(
          new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
          new int[]{C_DISABLED_TEXT, C_DANGER}));
      del.setBackground(buttonBg(C_PANEL, C_PRESSED, C_DISABLED_BG, 10));
      del.setPadding(dp(12), 0, dp(12), 0);
      del.setOnClickListener(v -> confirmDeleteAccount(id));
      card.addView(del, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH)));

      LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      cardLp.bottomMargin = dp(8);
      accountList.addView(card, cardLp);
    }

    Button add = pillButton("+  Tambah akun", false, 13);
    add.setBackground(buttonBg(C_PANEL2, C_PRESSED, C_DISABLED_BG, 14));
    add.setTextColor(new ColorStateList(
        new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
        new int[]{C_DISABLED_TEXT, C_ACCENT}));
    add.setOnClickListener(v -> promptNewAccount());
    LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(TOUCH));
    addLp.topMargin = dp(8);
    accountList.addView(add, addLp);
  }

  /* ---------- Notification panel ---------- */

  private void buildNotifPanel(FrameLayout screen) {
    notifPanel = overlayPanel();
    LinearLayout wrap = new LinearLayout(this);
    wrap.setOrientation(LinearLayout.VERTICAL);
    wrap.setBackgroundColor(C_BG);
    wrap.addView(panelHeader("Notifikasi", "Cek akun", v -> {
      hidePanels();
      syncAllNotifications();
    }), new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    notifSummary = label("", C_TEXT, 13, false);
    notifSummary.setBackground(bgStroke(C_PANEL, 12, C_LINE, 1));
    notifSummary.setPadding(dp(12), dp(12), dp(12), dp(12));
    LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    sumLp.setMargins(dp(16), dp(12), dp(16), dp(4));
    wrap.addView(notifSummary, sumLp);

    ScrollView sv = new ScrollView(this);
    notifList = new LinearLayout(this);
    notifList.setOrientation(LinearLayout.VERTICAL);
    notifList.setPadding(dp(16), dp(8), dp(16), dp(16));
    sv.addView(notifList, new ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    wrap.addView(sv, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    LinearLayout actions = new LinearLayout(this);
    actions.setOrientation(LinearLayout.VERTICAL);
    actions.setBackgroundColor(C_PANEL);
    actions.setPadding(dp(16), dp(12), dp(16), dp(16));

    Button approveAll = pillButton("Setujui semua", true, 13);
    approveAll.setOnClickListener(v -> {
      if (automating) {
        Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
        return;
      }
      hidePanels();
      approveAllPending();
    });
    actions.addView(approveAll, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(TOUCH)));

    LinearLayout second = new LinearLayout(this);
    second.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    rowLp.topMargin = dp(8);

    Button syncAll = pillButton("Cek semua akun", false, 12);
    syncAll.setOnClickListener(v -> {
      hidePanels();
      syncAllNotifications();
    });
    LinearLayout.LayoutParams halfLp = new LinearLayout.LayoutParams(0, dp(TOUCH), 1f);
    second.addView(syncAll, halfLp);

    Button clear = pillButton("Bersihkan", false, 12);
    clear.setOnClickListener(v -> {
      for (int i = 0; i < accounts.length(); i++) {
        JSONObject a = accounts.optJSONObject(i);
        if (a != null) notifStore.clearAccount(a.optInt("id"));
      }
      updateNotifBadge();
      refreshNotifPanel();
      Toast.makeText(this, "Daftar notif dibersihkan", Toast.LENGTH_SHORT).show();
    });
    LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(0, dp(TOUCH), 1f);
    clearLp.leftMargin = dp(8);
    second.addView(clear, clearLp);
    actions.addView(second, rowLp);

    wrap.addView(actions, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    notifPanel.addView(wrap, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    screen.addView(notifPanel, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
  }

  private void refreshNotifPanel() {
    if (notifList == null) return;
    notifList.removeAllViews();

    int total = 0;
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a != null) total += notifStore.list(a.optInt("id")).length();
    }
    if (notifSummary != null) {
      notifSummary.setText(total > 0
          ? total + " permintaan menunggu persetujuan"
          : "Tidak ada permintaan tertunda");
    }

    if (total == 0) {
      LinearLayout empty = new LinearLayout(this);
      empty.setOrientation(LinearLayout.VERTICAL);
      empty.setGravity(Gravity.CENTER);
      empty.setPadding(dp(24), dp(48), dp(24), dp(24));
      TextView t1 = label("Semua beres", C_TEXT, 17, true);
      t1.setGravity(Gravity.CENTER);
      empty.addView(t1);
      TextView t2 = label("Belum ada permintaan persetujuan.\nTekan \"Cek semua akun\" untuk memindai tiap akun.", C_MUTED, 13, false);
      t2.setGravity(Gravity.CENTER);
      t2.setLineSpacing(dp(3), 1f);
      LinearLayout.LayoutParams t2Lp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      t2Lp.topMargin = dp(6);
      empty.addView(t2, t2Lp);
      notifList.addView(empty, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
      return;
    }

    for (int i = 0; i < accounts.length(); i++) {
      final JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      final int id = a.optInt("id");
      JSONArray items = notifStore.list(id);
      if (items.length() == 0) continue;

      LinearLayout groupHead = new LinearLayout(this);
      groupHead.setOrientation(LinearLayout.HORIZONTAL);
      groupHead.setGravity(Gravity.CENTER_VERTICAL);
      groupHead.setPadding(dp(2), dp(10), dp(2), dp(6));
      TextView mention = label(mentionLabel(a), C_ACCENT, 13, true);
      groupHead.addView(mention);
      TextView accName = label("  ·  " + a.optString("name", "Akun"), C_MUTED, 12, false);
      groupHead.addView(accName);
      notifList.addView(groupHead, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

      for (int j = 0; j < items.length(); j++) {
        JSONObject it = items.optJSONObject(j);
        if (it == null) continue;
        String title = it.optString("title", "").trim();
        if (title.isEmpty()) title = "Permintaan akses";
        final String target = it.optString("url", "");

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bgStroke(C_PANEL, 12, C_LINE, 1));
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.setClickable(true);
        rippleForeground(card, 12);
        card.setOnClickListener(v -> openNotifItem(id, target));

        TextView titleView = label(title, C_TEXT, 13, false);
        titleView.setMaxLines(2);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(titleView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView sub = label("Ketuk untuk buka di akun ini", C_MUTED, 12, false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        card.addView(sub, subLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(8);
        notifList.addView(card, cardLp);
      }
    }
  }

  private void openNotifItem(final int id, final String url) {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    hidePanels();
    switchToUrl(id, isMuseUrl(url) ? url : HOME);
  }

  /* ---------- Popups and connector handoff ---------- */

  public final class Bridge {
    @JavascriptInterface
    public void open(String url) {
      if (url == null) return;
      ui.post(() -> routePopup(Uri.parse(url)));
    }

    @JavascriptInterface
    public void mediaOffer(String json) {
      ui.post(() -> showMediaDialog(parseItems(json)));
    }

    @JavascriptInterface
    public String mediaBegin(String name, String mime) {
      return media == null ? "" : media.begin(name, mime);
    }

    @JavascriptInterface
    public boolean mediaChunk(String token, String data) {
      return media != null && media.chunk(token, data);
    }

    @JavascriptInterface
    public boolean mediaEnd(String token) {
      return media != null && media.end(token);
    }

    @JavascriptInterface
    public void mediaAbort(String token) {
      if (media != null) media.abort(token);
    }
  }

  /* ---------- Media downloads ---------- */

  private static JSONArray parseItems(String json) {
    try {
      return new JSONArray(json == null ? "[]" : json);
    } catch (Exception e) {
      return new JSONArray();
    }
  }

  // The "Unduh" nav button lists every photo/video the page currently holds.
  private void openMediaPicker() {
    if (web == null) return;
    web.evaluateJavascript(Scripts.mediaScan(), value -> {
      JSONArray items;
      try {
        items = new JSONArray(value == null ? "[]" : value);
      } catch (Exception e) {
        items = new JSONArray();
      }
      showMediaDialog(items);
    });
  }

  private void showMediaDialog(JSONArray items) {
    if (items == null || items.length() == 0) {
      Toast.makeText(this, "Tidak ada foto atau video di halaman ini", Toast.LENGTH_SHORT).show();
      return;
    }
    int n = Math.min(items.length(), 60);
    final String[] labels = new String[n];
    for (int i = 0; i < n; i++) labels[i] = mediaLabel(items.optJSONObject(i));
    new AlertDialog.Builder(this)
        .setTitle("Unduh media")
        .setItems(labels, (d, which) -> startMedia(items.optJSONObject(which)))
        .setNegativeButton("Batal", null)
        .show();
  }

  private static String mediaLabel(JSONObject o) {
    if (o == null) return "Media";
    boolean video = "video".equalsIgnoreCase(o.optString("kind", "image"));
    StringBuilder sb = new StringBuilder(video ? "Video" : "Foto");
    int w = o.optInt("w", 0);
    int h = o.optInt("h", 0);
    if (w > 0 && h > 0) sb.append(' ').append(w).append('x').append(h);
    String name = o.optString("name", "");
    if (!name.isEmpty()) sb.append(" - ").append(name);
    return sb.toString();
  }

  private void startMedia(JSONObject o) {
    if (o == null) return;
    String url = o.optString("url", "");
    if (url.isEmpty()) return;
    String kind = o.optString("kind", "image");
    String name = o.optString("name", "");
    String scheme = lower(Uri.parse(url).getScheme());
    if (scheme.equals("http") || scheme.equals("https")) {
      if (media != null) media.startHttp(url, kind, name, null);
    } else if (scheme.equals("blob") || scheme.equals("data")) {
      grabInPage(url, name, kind);
    } else {
      Toast.makeText(this, "Media ini tidak bisa diunduh", Toast.LENGTH_SHORT).show();
    }
  }

  // blob:/data: only exist inside the page; the injected script reads the bytes
  // and pushes them to MediaDownloader in chunks.
  private void grabInPage(String url, String name, String kind) {
    if (web == null) return;
    web.evaluateJavascript("window.__museGrab&&window.__museGrab("
        + JSONObject.quote(url) + ","
        + JSONObject.quote(name == null ? "" : name) + ","
        + JSONObject.quote(kind == null ? "" : kind) + ")", null);
  }

  private void handleMediaRequest(String url, String contentDisposition, String mime) {
    if (url == null || url.isEmpty()) return;
    String kind = mime != null && lower(mime).startsWith("video/") ? "video" : "image";
    String name = MediaDownloader.nameFromDisposition(contentDisposition);
    String scheme = lower(Uri.parse(url).getScheme());
    if (scheme.equals("http") || scheme.equals("https")) {
      if (media != null) media.startHttp(url, kind, name, null);
    } else if (scheme.equals("blob") || scheme.equals("data")) {
      grabInPage(url, name, kind);
    }
  }

  /* ---------- Download center: media from every account ---------- */

  private static final class MediaEntry {
    final int accountId;
    final JSONObject item;

    MediaEntry(int accountId, JSONObject item) {
      this.accountId = accountId;
      this.item = item;
    }
  }

  private static String mediaKey(int accountId, String url) {
    return accountId + "|" + url;
  }

  private void buildDownloadPanel(FrameLayout screen) {
    downloadPanel = overlayPanel();
    LinearLayout wrap = new LinearLayout(this);
    wrap.setOrientation(LinearLayout.VERTICAL);
    wrap.setBackgroundColor(C_BG);
    wrap.addView(panelHeader("Unduhan", "Scan akun", v -> {
      hidePanels();
      syncAllMedia();
    }), new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    downloadSummary = label("", C_TEXT, 13, false);
    downloadSummary.setBackground(bgStroke(C_PANEL, 12, C_LINE, 1));
    downloadSummary.setPadding(dp(12), dp(12), dp(12), dp(12));
    LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    sumLp.setMargins(dp(16), dp(12), dp(16), dp(8));
    wrap.addView(downloadSummary, sumLp);

    HorizontalScrollView filterScroll = new HorizontalScrollView(this);
    filterScroll.setHorizontalScrollBarEnabled(false);
    filterScroll.setPadding(dp(16), 0, dp(16), dp(8));
    downloadFilterRow = new LinearLayout(this);
    downloadFilterRow.setOrientation(LinearLayout.HORIZONTAL);
    downloadFilterRow.setGravity(Gravity.CENTER_VERTICAL);
    filterScroll.addView(downloadFilterRow, new HorizontalScrollView.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    wrap.addView(filterScroll, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    ScrollView sv = new ScrollView(this);
    downloadList = new LinearLayout(this);
    downloadList.setOrientation(LinearLayout.VERTICAL);
    downloadList.setPadding(dp(16), dp(4), dp(16), dp(16));
    sv.addView(downloadList, new ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    wrap.addView(sv, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    LinearLayout actions = new LinearLayout(this);
    actions.setOrientation(LinearLayout.VERTICAL);
    actions.setBackgroundColor(C_PANEL);
    actions.setPadding(dp(16), dp(12), dp(16), dp(16));

    dlSelectedBtn = pillButton("Download dipilih", true, 13);
    dlSelectedBtn.setOnClickListener(v -> downloadSelected());
    actions.addView(dlSelectedBtn, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(TOUCH)));

    LinearLayout second = new LinearLayout(this);
    second.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    rowLp.topMargin = dp(8);

    dlAllBtn = pillButton("Download semua", false, 12);
    dlAllBtn.setOnClickListener(v -> downloadAllInFilter());
    second.addView(dlAllBtn, new LinearLayout.LayoutParams(0, dp(TOUCH), 1f));

    Button pageBtn = pillButton("Halaman ini", false, 12);
    pageBtn.setOnClickListener(v -> openMediaPicker());
    LinearLayout.LayoutParams halfLp = new LinearLayout.LayoutParams(0, dp(TOUCH), 1f);
    halfLp.leftMargin = dp(8);
    second.addView(pageBtn, halfLp);
    actions.addView(second, rowLp);

    wrap.addView(actions, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    downloadPanel.addView(wrap, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    screen.addView(downloadPanel, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
  }

  private void openDownloadPanel() {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    hidePanels();
    if (downloadFilter != 0 && findAccount(downloadFilter) == null) downloadFilter = 0;
    refreshDownloadPanel();
    downloadPanel.setVisibility(View.VISIBLE);
  }

  private Button filterChip(String text, boolean active, int accountId) {
    Button chip = pillButton(text, active, 12);
    chip.setOnClickListener(v -> {
      downloadFilter = accountId;
      refreshDownloadPanel();
    });
    return chip;
  }

  private List<MediaEntry> filterEntries() {
    List<MediaEntry> out = new ArrayList<>();
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      int id = a.optInt("id");
      if (downloadFilter != 0 && id != downloadFilter) continue;
      JSONArray items = mediaIndex.list(id);
      for (int j = 0; j < items.length(); j++) {
        JSONObject o = items.optJSONObject(j);
        if (o == null || o.optString("url", "").isEmpty()) continue;
        out.add(new MediaEntry(id, o));
      }
    }
    return out;
  }

  private void refreshDownloadPanel() {
    if (downloadPanel == null) return;
    if (downloadFilter != 0 && findAccount(downloadFilter) == null) downloadFilter = 0;

    downloadFilterRow.removeAllViews();
    LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH));
    chipLp.rightMargin = dp(8);
    downloadFilterRow.addView(
        filterChip("Semua (" + mediaIndex.total() + ")", downloadFilter == 0, 0), chipLp);
    for (int i = 0; i < accounts.length(); i++) {
      final JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      final int id = a.optInt("id");
      String text = mentionLabel(a) + " (" + mediaIndex.list(id).length() + ")";
      downloadFilterRow.addView(filterChip(text, downloadFilter == id, id), chipLp);
    }

    downloadList.removeAllViews();
    List<MediaEntry> entries = filterEntries();
    if (entries.isEmpty()) {
      LinearLayout empty = new LinearLayout(this);
      empty.setOrientation(LinearLayout.VERTICAL);
      empty.setGravity(Gravity.CENTER);
      empty.setPadding(dp(24), dp(48), dp(24), dp(24));
      TextView t1 = label("Belum ada media", C_TEXT, 17, true);
      t1.setGravity(Gravity.CENTER);
      empty.addView(t1);
      TextView t2 = label("Tekan \"Scan akun\" untuk menarik foto dan video dari semua akun muse. "
          + "Bisa juga tekan lama media di halaman untuk mengunduh langsung.", C_MUTED, 13, false);
      t2.setGravity(Gravity.CENTER);
      t2.setLineSpacing(dp(3), 1f);
      LinearLayout.LayoutParams t2Lp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      t2Lp.topMargin = dp(6);
      empty.addView(t2, t2Lp);
      downloadList.addView(empty, new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    } else {
      for (final MediaEntry e : entries) {
        final JSONObject o = e.item;
        final String url = o.optString("url", "");
        final String key = mediaKey(e.accountId, url);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(bgStroke(C_PANEL, 12, C_LINE, 1));
        row.setPadding(dp(8), dp(10), dp(12), dp(10));
        row.setClickable(true);
        rippleForeground(row, 12);

        final CheckBox cb = new CheckBox(this);
        cb.setChecked(mediaChecked.contains(key));
        cb.setButtonTintList(ColorStateList.valueOf(C_ACCENT));
        cb.setOnCheckedChangeListener((b, checked) -> {
          if (checked) mediaChecked.add(key);
          else mediaChecked.remove(key);
          updateDownloadButtons();
        });
        row.addView(cb, new LinearLayout.LayoutParams(dp(TOUCH), dp(TOUCH)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = label(mediaLabel(o), C_TEXT, 14, false);
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(title, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        JSONObject acc = findAccount(e.accountId);
        String accName = acc == null ? "Akun " + e.accountId : acc.optString("name", "Akun " + e.accountId);
        TextView sub = label("Akun: " + accName, C_MUTED, 12, false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        texts.addView(sub, subLp);
        LinearLayout.LayoutParams textsLp = new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textsLp.leftMargin = dp(4);
        row.addView(texts, textsLp);
        row.setOnClickListener(v -> cb.toggle());

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = dp(8);
        downloadList.addView(row, rowLp);
      }
    }
    updateDownloadButtons();
  }

  private void updateDownloadButtons() {
    List<MediaEntry> entries = filterEntries();
    if (downloadSummary != null) {
      downloadSummary.setText(mediaIndex.total() + " media dari " + accounts.length()
          + " akun · " + mediaChecked.size() + " dipilih · tampil " + entries.size());
    }
    if (dlSelectedBtn != null) {
      int checked = mediaChecked.size();
      dlSelectedBtn.setEnabled(checked > 0);
      dlSelectedBtn.setText(checked > 0 ? "Download dipilih (" + checked + ")" : "Download dipilih");
    }
    if (dlAllBtn != null) {
      dlAllBtn.setEnabled(!entries.isEmpty());
      dlAllBtn.setText(entries.isEmpty() ? "Download semua" : "Download semua (" + entries.size() + ")");
    }
  }

  private void downloadSelected() {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    List<MediaEntry> picks = new ArrayList<>();
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a == null) continue;
      int id = a.optInt("id");
      JSONArray items = mediaIndex.list(id);
      for (int j = 0; j < items.length(); j++) {
        JSONObject o = items.optJSONObject(j);
        if (o == null) continue;
        String url = o.optString("url", "");
        if (!url.isEmpty() && mediaChecked.contains(mediaKey(id, url))) {
          picks.add(new MediaEntry(id, o));
        }
      }
    }
    startBatch(picks);
  }

  private void downloadAllInFilter() {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    startBatch(filterEntries());
  }

  private void startBatch(List<MediaEntry> picks) {
    if (picks == null || picks.isEmpty()) {
      Toast.makeText(this, "Belum ada media untuk diunduh", Toast.LENGTH_SHORT).show();
      return;
    }
    int queued = 0;
    for (MediaEntry e : picks) {
      if (startIndexed(e.accountId, e.item)) queued++;
    }
    if (queued > 0) {
      Toast.makeText(this, "Mengunduh " + queued + " media...", Toast.LENGTH_SHORT).show();
    }
  }

  private boolean startIndexed(int accountId, JSONObject o) {
    if (o == null) return false;
    String url = o.optString("url", "");
    if (url.isEmpty()) return false;
    String kind = o.optString("kind", "image");
    String name = o.optString("name", "");
    String scheme = lower(Uri.parse(url).getScheme());
    if (scheme.equals("http") || scheme.equals("https")) {
      if (media == null) return false;
      media.startHttp(url, kind, name, cookieForAccount(accountId, url));
      return true;
    }
    if (scheme.equals("data")) {
      grabInPage(url, name, kind);
      return true;
    }
    if (scheme.equals("blob")) {
      if (accountId != activeId) {
        Toast.makeText(this, "Media sementara (blob) hanya bisa diunduh saat akunnya aktif",
            Toast.LENGTH_SHORT).show();
        return false;
      }
      grabInPage(url, name, kind);
      return true;
    }
    Toast.makeText(this, "Media ini tidak bisa diunduh", Toast.LENGTH_SHORT).show();
    return false;
  }

  // Live WebView jar for the active account; otherwise the account's saved
  // cookie snapshot (muse hosts only) so private attachments still open.
  private String cookieForAccount(int id, String url) {
    if (id == activeId) {
      String live = CookieManager.getInstance().getCookie(url);
      if (live != null && !live.isEmpty()) return live;
    }
    String raw = prefs.getString("cookies_" + id, null);
    if (raw == null) return null;
    String host = lower(Uri.parse(url).getHost());
    if (host.isEmpty()) return null;
    try {
      JSONObject jar = new JSONObject(raw);
      StringBuilder sb = new StringBuilder();
      Iterator<String> keys = jar.keys();
      while (keys.hasNext()) {
        String key = keys.next();
        String keyHost = lower(Uri.parse(key).getHost());
        if (keyHost.isEmpty()) continue;
        if (!host.equals(keyHost) && !host.endsWith("." + keyHost)) continue;
        if (sb.length() > 0) sb.append("; ");
        sb.append(jar.optString(key, ""));
      }
      return sb.length() == 0 ? null : sb.toString();
    } catch (Exception e) {
      return null;
    }
  }

  private void syncAllMedia() {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    final List<Integer> ids = new ArrayList<>();
    for (int i = 0; i < accounts.length(); i++) {
      JSONObject a = accounts.optJSONObject(i);
      if (a != null) ids.add(a.optInt("id"));
    }
    if (ids.isEmpty()) {
      Toast.makeText(this, "Belum ada akun", Toast.LENGTH_SHORT).show();
      return;
    }
    final int backId = activeId;
    final String backUrl = web.getUrl() == null ? HOME : web.getUrl();
    beginAutomation("Scan media 0/" + ids.size() + " akun...");
    saveState(backId, () -> runMediaSync(ids, 0, backId, backUrl, new int[]{0}));
  }

  private void runMediaSync(final List<Integer> ids, final int index,
                            final int backId, final String backUrl, final int[] found) {
    if (index >= ids.size()) {
      reopenDownloads = true;
      finishAutomation(backId, backUrl, "Selesai: " + found[0] + " media ditemukan");
      return;
    }
    final int id = ids.get(index);
    JSONObject acc = findAccount(id);
    setTaskStatus(true, "Scan media " + mentionLabel(acc) + " (" + (index + 1) + "/" + ids.size() + ")");
    activateSession(id);
    awaitPageLoad(() -> ui.postDelayed(() -> {
      if (web == null) {
        runMediaSync(ids, index + 1, backId, backUrl, found);
        return;
      }
      web.evaluateJavascript(Scripts.mediaScan(), value -> ui.postDelayed(() -> {
        int n = 0;
        try {
          JSONArray arr = new JSONArray(value == null ? "[]" : value);
          n = arr.length();
          mediaIndex.merge(id, arr);
        } catch (Exception ignored) {
        }
        found[0] += n;
        saveCookies(id);
        runMediaSync(ids, index + 1, backId, backUrl, found);
      }, 500));
    }, 2500));
    web.loadUrl(HOME);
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

  // Everything stays inside the app: popups (including OAuth connector windows)
  // are loaded in the main WebView instead of being handed to Chrome. Desktop
  // does the same with an embedded popup window.
  private boolean routePopup(Uri uri) {
    String scheme = lower(uri.getScheme());
    String raw = uri.toString();
    if (scheme.equals("intent")) {
      // Some pages wrap a real URL inside intent://...#Intent;...;end. Take the
      // embedded http(s) URL and load it here instead of firing an external app.
      try {
        android.content.Intent parsed = android.content.Intent.parseUri(raw, android.content.Intent.URI_INTENT_SCHEME);
        if (parsed != null && parsed.getData() != null) {
          Uri data = parsed.getData();
          String ds = lower(data.getScheme());
          if ((ds.equals("http") || ds.equals("https")) && web != null) {
            web.loadUrl(data.toString());
            return true;
          }
        }
      } catch (Exception ignored) {
      }
      return true;
    }
    if (!scheme.equals("http") && !scheme.equals("https")) {
      return false;
    }
    if (web != null) web.loadUrl(raw);
    return true;
  }

  private boolean handleMainNav(Uri uri) {
    String scheme = lower(uri.getScheme());
    if (scheme.equals("http") || scheme.equals("https")) {
      // Main-frame navigation (including connector sign-in pages) stays inside
      // the WebView. Returning false lets WebView load it. Never bounce out.
      return false;
    }
    if (scheme.equals("about") || scheme.equals("javascript") || scheme.equals("data") || scheme.equals("blob")) {
      return false;
    }
    // Unsupported schemes (intent, market, mailto, tel, custom apps) are swallowed
    // so nothing outside the launcher opens.
    return true;
  }

  private static String lower(String s) {
    return s == null ? "" : s.toLowerCase();
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    if (web != null) web.resumeTimers();
    if (waitingInstallPermission && canInstallPackages()) {
      waitingInstallPermission = false;
      File f = ApkProvider.file(this);
      if (f.exists() && f.length() > 0) installUpdate();
      else startUpdateDownload();
    } else {
      // Catch releases published while the app was in the background.
      ui.postDelayed(() -> checkUpdate(true), 600);
      ui.removeCallbacks(updatePoll);
      ui.postDelayed(updatePoll, UPDATE_POLL_MS);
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
    if (silent && now - lastUpdateCheck < UPDATE_RESUME_GAP_MS) return;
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
          latestTag = null;
          latestApkUrl = null;
          if (updateBanner != null) updateBanner.setVisibility(View.GONE);
          File stale = ApkProvider.file(this);
          if (stale.exists()) stale.delete();
          updatePrefs().edit().remove("ready_tag").apply();
          if (!silent) {
            Toast.makeText(this, "Sudah versi terbaru (" + appVersion() + ")", Toast.LENGTH_SHORT).show();
          }
          return;
        }
        latestTag = foundTag;
        latestApkUrl = foundUrl;
        // Auto-update: fetch the APK as soon as a new release appears, then
        // hand it to the system installer without waiting for a tap.
        showUpdateState();
        if (!updateReady(latestTag)) startUpdateDownload();
      });
    }, "muse-update-check").start();
  }

  private SharedPreferences updatePrefs() {
    return getSharedPreferences(UPDATE_PREFS, MODE_PRIVATE);
  }

  // A cached update is only trusted when the tag matches and the file still
  // starts with a zip header (PK), so a truncated download is never installed.
  private static boolean validApk(File f) {
    if (f == null || !f.exists() || f.length() < 1024) return false;
    try (FileInputStream in = new FileInputStream(f)) {
      byte[] h = new byte[2];
      return in.read(h) == 2 && h[0] == 'P' && h[1] == 'K';
    } catch (Exception e) {
      return false;
    }
  }

  private boolean updateReady(String tag) {
    if (tag == null) return false;
    return tag.equals(updatePrefs().getString("ready_tag", ""))
        && validApk(ApkProvider.file(this));
  }

  private void onUpdateButton() {
    if (latestTag == null || latestApkUrl == null) return;
    if (updateReady(latestTag)) installUpdate();
    else if (!downloadingUpdate) startUpdateDownload();
  }

  private void showUpdateState() {
    if (latestTag == null) return;
    if (updateBanner != null) updateBanner.setVisibility(View.VISIBLE);
    if (updateReady(latestTag)) {
      if (updateText != null) updateText.setText("Update " + latestTag + " siap dipasang");
      if (updateBtn != null) {
        updateBtn.setEnabled(true);
        updateBtn.setText("Pasang");
      }
      autoInstallReady();
      return;
    }
    if (downloadingUpdate) return;
    if (updateText != null) updateText.setText("Versi " + latestTag + " tersedia");
    if (updateBtn != null) {
      updateBtn.setEnabled(true);
      updateBtn.setText("Unduh");
    }
  }

  // Opens the system installer once per downloaded tag. If the "install unknown
  // apps" permission is still off, the banner asks for one tap instead of
  // throwing the user into Settings unprompted.
  private void autoInstallReady() {
    if (latestTag == null || !updateReady(latestTag)) return;
    if (!canInstallPackages()) {
      if (updateText != null) updateText.setText("Update " + latestTag + " siap · ketuk Pasang");
      return;
    }
    if (latestTag.equals(autoInstallTag)) return;
    autoInstallTag = latestTag;
    installUpdate();
  }

  private void startUpdateDownload() {
    if (downloadingUpdate || latestApkUrl == null || latestTag == null) return;
    final String tag = latestTag;
    final String url = latestApkUrl;
    File out = ApkProvider.file(this);
    if (!updateReady(tag)) {
      updatePrefs().edit().remove("ready_tag").apply();
      if (out.exists()) out.delete();
    }
    downloadingUpdate = true;
    if (updateBtn != null) {
      updateBtn.setEnabled(false);
      updateBtn.setText("Mengunduh…");
    }
    if (updateText != null) updateText.setText("Mengunduh update " + tag + "…");
    final int[] lastPct = {0};
    new Thread(() -> {
      boolean ok = false;
      HttpURLConnection c = null;
      File tmp = new File(getCacheDir(), ApkProvider.FILE_NAME + ".part");
      File target = ApkProvider.file(this);
      try {
        c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "MuseMultidesk-Android");
        int code = c.getResponseCode();
        if (code == 200) {
          long total = c.getContentLengthLong();
          long read = 0;
          long lastPost = 0;
          try (InputStream in = c.getInputStream();
               OutputStream os = new FileOutputStream(tmp)) {
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) {
              os.write(b, 0, n);
              read += n;
              long now = System.currentTimeMillis();
              if (total > 0 && now - lastPost > 400) {
                lastPost = now;
                final int pct = (int) Math.min(99, read * 100 / total);
                ui.post(() -> {
                  if (downloadingUpdate && pct > lastPct[0] && updateText != null) {
                    lastPct[0] = pct;
                    updateText.setText("Mengunduh update " + tag + "… " + pct + "%");
                  }
                });
              }
            }
            os.flush();
          }
          if (validApk(tmp)) {
            if (target.exists()) target.delete();
            ok = tmp.renameTo(target) && validApk(target);
          }
        }
      } catch (Exception ignored) {
      } finally {
        if (c != null) c.disconnect();
        if (tmp.exists()) tmp.delete();
      }
      final boolean done = ok;
      ui.post(() -> {
        downloadingUpdate = false;
        if (!done) {
          showUpdateState();
          Toast.makeText(this, "Gagal mengunduh update", Toast.LENGTH_SHORT).show();
          return;
        }
        updatePrefs().edit().putString("ready_tag", tag).apply();
        autoInstallTag = null;
        Toast.makeText(this, "Update " + tag + " siap dipasang", Toast.LENGTH_SHORT).show();
        showUpdateState();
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
      if (updateBtn != null) updateBtn.setText("Pasang");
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

  private void hidePanels() {
    if (accountPanel != null) accountPanel.setVisibility(View.GONE);
    if (notifPanel != null) notifPanel.setVisibility(View.GONE);
    if (groupPanel != null) groupPanel.setVisibility(View.GONE);
    if (downloadPanel != null) downloadPanel.setVisibility(View.GONE);
  }

  private void openAccountPanel() {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    hidePanels();
    refreshAccountList();
    accountPanel.setVisibility(View.VISIBLE);
  }

  private void openNotifPanel() {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    hidePanels();
    refreshNotifPanel();
    notifPanel.setVisibility(View.VISIBLE);
  }

  private void setTaskStatus(boolean show, String msg) {
    if (taskStatus == null) return;
    taskStatus.setVisibility(show ? View.VISIBLE : View.GONE);
    if (msg != null) taskStatus.setText(msg);
  }

  private void beginAutomation(String msg) {
    automating = true;
    reopenDownloads = false;
    accountBtn.setEnabled(false);
    notifBtn.setEnabled(false);
    groupBtn.setEnabled(false);
    reloadBtn.setEnabled(false);
    if (downloadBtn != null) downloadBtn.setEnabled(false);
    accountChip.setEnabled(false);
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
      reloadBtn.setEnabled(true);
      if (downloadBtn != null) downloadBtn.setEnabled(true);
      accountChip.setEnabled(true);
      setTaskStatus(false, "");
      updateNotifBadge();
      if (reopenDownloads) {
        reopenDownloads = false;
        hidePanels();
        refreshDownloadPanel();
        if (downloadPanel != null) downloadPanel.setVisibility(View.VISIBLE);
      }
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
    groupPanel.setBackgroundColor(C_BG);
    groupPanel.setClickable(true);
    groupPanel.setVisibility(View.GONE);

    LinearLayout head = panelHeader("Grup", "Peserta", v -> showParticipantPicker());
    Button back = (Button) head.getChildAt(0);
    back.setOnClickListener(v -> closeGroupPanel());
    groupPanel.addView(head, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    HorizontalScrollView partScroll = new HorizontalScrollView(this);
    partScroll.setHorizontalScrollBarEnabled(false);
    partScroll.setBackgroundColor(C_PANEL);
    groupPartRow = new LinearLayout(this);
    groupPartRow.setOrientation(LinearLayout.HORIZONTAL);
    groupPartRow.setGravity(Gravity.CENTER_VERTICAL);
    groupPartRow.setPadding(dp(12), dp(4), dp(12), dp(8));
    partScroll.addView(groupPartRow, new HorizontalScrollView.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    groupPanel.addView(partScroll, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    groupScroll = new ScrollView(this);
    groupMessages = new LinearLayout(this);
    groupMessages.setOrientation(LinearLayout.VERTICAL);
    groupMessages.setPadding(dp(12), dp(10), dp(12), dp(10));
    groupScroll.addView(groupMessages, new ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    groupPanel.addView(groupScroll, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

    groupStatus = label("", 0xFFC9D1FF, 12, false);
    groupStatus.setBackgroundColor(C_PANEL2);
    groupStatus.setPadding(dp(12), dp(5), dp(12), dp(5));
    groupStatus.setVisibility(View.GONE);
    groupPanel.addView(groupStatus, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    LinearLayout inputRow = new LinearLayout(this);
    inputRow.setOrientation(LinearLayout.HORIZONTAL);
    inputRow.setGravity(Gravity.CENTER_VERTICAL);
    inputRow.setBackgroundColor(C_PANEL);
    inputRow.setPadding(dp(12), dp(8), dp(12), dp(10));

    groupInput = new EditText(this);
    groupInput.setHint("Tulis pesan... @akun1 untuk pilih akun");
    groupInput.setHintTextColor(C_HINT);
    groupInput.setTextColor(C_TEXT);
    groupInput.setTextSize(14);
    groupInput.setMaxLines(4);
    groupInput.setBackground(bgStroke(C_PANEL2, 18, C_LINE, 1));
    groupInput.setPadding(dp(14), dp(9), dp(14), dp(9));
    groupInput.setInputType(InputType.TYPE_CLASS_TEXT
        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
        | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    inputRow.addView(groupInput, new LinearLayout.LayoutParams(
        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

    groupSend = pillButton("Kirim", true, 13);
    groupSend.setOnClickListener(v -> sendGroupMessage());
    LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH));
    sendLp.leftMargin = dp(8);
    inputRow.addView(groupSend, sendLp);
    groupPanel.addView(inputRow, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    screen.addView(groupPanel, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
  }

  private void openGroupPanel() {
    if (automating) {
      Toast.makeText(this, "Tunggu proses selesai", Toast.LENGTH_SHORT).show();
      return;
    }
    if (groupPanel == null) return;
    hidePanels();
    refreshParticipantLabel();
    renderGroupMessages();
    groupPanel.setVisibility(View.VISIBLE);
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
    if (groupPartRow == null) return;
    groupPartRow.removeAllViews();
    List<Integer> ids = getParticipantIds();
    if (ids.isEmpty()) {
      TextView none = label("Belum ada peserta", C_MUTED, 12, false);
      LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      nlp.rightMargin = dp(8);
      groupPartRow.addView(none, nlp);
    }
    for (int i = 0; i < ids.size(); i++) {
      JSONObject a = findAccount(ids.get(i));
      if (a == null) continue;
      TextView chip = label(mentionLabel(a), C_ACCENT, 12, true);
      chip.setBackground(bg(0xFF22314D, 14));
      chip.setPadding(dp(10), dp(5), dp(10), dp(5));
      LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      clp.rightMargin = dp(6);
      groupPartRow.addView(chip, clp);
    }
    Button edit = pillButton("+ Peserta", false, 12);
    edit.setBackground(buttonBg(C_PANEL2, C_PRESSED, C_DISABLED_BG, 14));
    edit.setOnClickListener(v -> showParticipantPicker());
    groupPartRow.addView(edit, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOUCH)));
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

  private View groupMessageView(JSONObject m) {
    boolean me = "me".equals(m.optString("who", ""));
    String whoText;
    if (me) {
      whoText = "Saya";
    } else {
      JSONObject a = findAccount(m.optInt("id"));
      whoText = a != null ? mentionLabel(a) : "@akun" + m.optInt("id");
    }

    LinearLayout outer = new LinearLayout(this);
    outer.setOrientation(LinearLayout.VERTICAL);
    outer.setGravity(me ? Gravity.END : Gravity.START);

    TextView who = label(whoText, C_MUTED, 11, false);
    who.setPadding(dp(4), 0, dp(4), dp(2));
    outer.addView(who, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    TextView bubble = new TextView(this);
    bubble.setText(m.optString("text", ""));
    bubble.setTextSize(14);
    bubble.setTextColor(C_TEXT);
    bubble.setTextIsSelectable(true);
    bubble.setLineSpacing(dp(2), 1f);
    bubble.setPadding(dp(12), dp(9), dp(12), dp(9));
    bubble.setBackground(bgStroke(me ? 0xFF233B5C : C_PANEL2, 16,
        me ? 0xFF3B6392 : C_LINE, 1));
    bubble.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.82f));
    outer.addView(bubble, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    outer.setLayoutParams(new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) outer.getLayoutParams();
    lp.bottomMargin = dp(8);
    return outer;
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

  private void promptNewAccount() {
    final EditText input = new EditText(this);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
    input.setHint("Nama akun");
    input.setHintTextColor(C_HINT);
    input.setTextColor(C_TEXT);
    input.setTextSize(15);
    input.setSingleLine(true);
    input.setBackground(bgStroke(C_PANEL2, 12, C_LINE, 1));
    input.setPadding(dp(14), dp(12), dp(14), dp(12));

    FrameLayout holder = new FrameLayout(this);
    holder.setPadding(dp(20), dp(8), dp(20), dp(4));
    holder.addView(input, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    new AlertDialog.Builder(this)
        .setTitle("Akun baru")
        .setView(holder)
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
          refreshAccountList();
          if (accountPanel != null && accountPanel.getVisibility() != View.VISIBLE) {
            openAccountPanel();
          }
          Toast.makeText(this, "Akun \"" + name + "\" ditambahkan", Toast.LENGTH_SHORT).show();
        })
        .setNegativeButton("Batal", null)
        .show();
  }

  private void confirmDeleteAccount(final int removeId) {
    if (accounts.length() <= 1) {
      Toast.makeText(this, "Minimal satu akun", Toast.LENGTH_SHORT).show();
      return;
    }
    final JSONObject target = findAccount(removeId);
    if (target == null) return;
    String name = target.optString("name", "Akun");
    new AlertDialog.Builder(this)
        .setTitle("Hapus akun?")
        .setMessage("\"" + name + "\" akan dihapus beserta cookie, sesi, dan notifnya.")
        .setPositiveButton("Hapus", (d, w) -> {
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
          if (removeId == activeId) {
            JSONObject first = accounts.optJSONObject(0);
            activeId = first == null ? 1 : first.optInt("id", 1);
            prefs.edit().putInt("active", activeId).apply();
            restoreCookies(activeId);
            pendingLs = prefs.getString("ls_" + activeId, null);
            updateAccountLabel();
            if (web != null) web.loadUrl(HOME);
          }
          refreshAccountList();
          refreshNotifPanel();
          Toast.makeText(this, "Akun dihapus", Toast.LENGTH_SHORT).show();
        })
        .setNegativeButton("Batal", null)
        .show();
  }

  private void switchTo(int id) {
    switchToUrl(id, HOME);
  }

  private void switchToUrl(final int id, final String url) {
    if (automating) return;
    if (findAccount(id) == null) return;
    final String target = url == null || url.isEmpty() ? HOME : url;
    if (id == activeId) {
      if (web != null) web.loadUrl(target);
      return;
    }
    saveState(activeId, () -> {
      activeId = id;
      prefs.edit().putInt("active", activeId).apply();
      restoreCookies(activeId);
      pendingLs = prefs.getString("ls_" + activeId, null);
      updateAccountLabel();
      if (web != null) web.loadUrl(target);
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
    if (keyCode == KeyEvent.KEYCODE_BACK) {
      if (accountPanel != null && accountPanel.getVisibility() == View.VISIBLE) {
        hidePanels();
        return true;
      }
      if (notifPanel != null && notifPanel.getVisibility() == View.VISIBLE) {
        hidePanels();
        return true;
      }
      if (groupPanel != null && groupPanel.getVisibility() == View.VISIBLE) {
        if (!groupSending) {
          closeGroupPanel();
          return true;
        }
        Toast.makeText(this, "Tunggu balasan grup selesai", Toast.LENGTH_SHORT).show();
        return true;
      }
      if (downloadPanel != null && downloadPanel.getVisibility() == View.VISIBLE) {
        hidePanels();
        return true;
      }
      if (web != null && web.canGoBack()) {
        web.goBack();
        return true;
      }
    }
    return super.onKeyDown(keyCode, event);
  }

  @Override
  protected void onPause() {
    resumed = false;
    ui.removeCallbacks(updatePoll);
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
    ui.removeCallbacks(updatePoll);
    dropTempPopup();
    if (media != null) media.shutdown();
    if (web != null) {
      saveCookies(activeId);
      web.removeAllViews();
      web.destroy();
      web = null;
    }
    super.onDestroy();
  }
}
