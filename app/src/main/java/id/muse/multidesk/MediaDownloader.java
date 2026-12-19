package id.muse.multidesk;

import android.content.Context;
import android.os.Handler;
import android.util.Base64;
import android.webkit.CookieManager;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Two input paths, one destination:
//  - http(s) media is streamed here with the WebView cookie jar, so private
//    muse attachments still download.
//  - blob:/data: media is read by the page itself and pushed in as base64
//    chunks, because only the page can dereference those URLs.
final class MediaDownloader {
  interface Host {
    String pageUrl();

    String userAgent();
  }

  private static final int CONNECT_TIMEOUT = 15000;
  private static final int READ_TIMEOUT = 30000;
  private static final Pattern DISP_STAR =
      Pattern.compile("filename\\*=UTF-8''([^;]+)", Pattern.CASE_INSENSITIVE);
  private static final Pattern DISP_PLAIN =
      Pattern.compile("filename=\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE);
  private static final Pattern HAS_EXT = Pattern.compile("\\.[a-z0-9]{2,5}$", Pattern.CASE_INSENSITIVE);

  private final Context ctx;
  private final Handler ui;
  private final Host host;
  private final Map<String, MediaSaver.Sink> open = new HashMap<>();
  private final java.util.concurrent.ExecutorService queue =
      java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "muse-download");
        t.setDaemon(true);
        return t;
      });
  private int seq;

  MediaDownloader(Context ctx, Handler ui, Host host) {
    this.ctx = ctx.getApplicationContext();
    this.ui = ui;
    this.host = host;
  }

  // One worker drains the queue, so "download semua" does not fire thirty
  // sockets at once on a 2 GB phone. cookieHeader is the owning account's
  // cookie jar for muse hosts; when null the live WebView jar is used.
  void startHttp(final String url, final String kindHint, final String nameHint,
                 final String cookieHeader) {
    queue.execute(() -> fetch(url, kindHint, nameHint, cookieHeader));
  }

  private void fetch(String url, String kindHint, String nameHint, String cookieHeader) {
    MediaSaver.Sink sink = null;
    String saved = "";
    try {
      HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
      c.setConnectTimeout(CONNECT_TIMEOUT);
      c.setReadTimeout(READ_TIMEOUT);
      c.setInstanceFollowRedirects(true);
      c.setRequestProperty("Accept", "*/*");
      String ua = host.userAgent();
      if (ua != null) c.setRequestProperty("User-Agent", ua);
      String ref = host.pageUrl();
      if (ref != null && (ref.startsWith("http://") || ref.startsWith("https://"))) {
        c.setRequestProperty("Referer", ref);
      }
      String cookie = cookieHeader;
      if (cookie == null || cookie.isEmpty()) cookie = CookieManager.getInstance().getCookie(url);
      if (cookie != null) c.setRequestProperty("Cookie", cookie);
      int code = c.getResponseCode();
      if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
      String mime = clean(c.getContentType());
      if (mime.isEmpty() || mime.equals("application/octet-stream") || mime.startsWith("text/")) {
        String guess = mimeFromUrl(url);
        if (!guess.isEmpty()) mime = guess;
      }
      if (mime.isEmpty()) mime = isVideo(kindHint) ? "video/mp4" : "image/jpeg";
      String name = nameFromDisposition(c.getHeaderField("Content-Disposition"));
      if (name.isEmpty()) name = nameHint == null ? "" : nameHint;
      if (name.isEmpty()) name = nameFromUrl(url);
      sink = MediaSaver.open(ctx, displayName(name, mime), mime);
      saved = sink.displayName;
      copy(c.getInputStream(), sink.out);
      MediaSaver.finish(ctx, sink);
      sink = null;
      say("Tersimpan: " + saved);
    } catch (Exception e) {
      if (sink != null) MediaSaver.abort(ctx, sink);
      say("Gagal mengunduh: " + reason(e));
    }
  }

  synchronized String begin(String name, String mime) {
    try {
      String type = clean(mime);
      if (type.isEmpty()) type = "image/jpeg";
      MediaSaver.Sink sink = MediaSaver.open(ctx, displayName(name, type), type);
      String token = "m" + (++seq);
      open.put(token, sink);
      return token;
    } catch (Exception e) {
      say("Gagal membuka file: " + reason(e));
      return "";
    }
  }

  synchronized boolean chunk(String token, String data) {
    MediaSaver.Sink sink = token == null ? null : open.get(token);
    if (sink == null) return false;
    try {
      sink.out.write(Base64.decode(data, Base64.DEFAULT));
      return true;
    } catch (Exception e) {
      open.remove(token);
      MediaSaver.abort(ctx, sink);
      say("Gagal menulis: " + reason(e));
      return false;
    }
  }

  synchronized boolean end(String token) {
    MediaSaver.Sink sink = token == null ? null : open.remove(token);
    if (sink == null) return false;
    try {
      MediaSaver.finish(ctx, sink);
      say("Tersimpan: " + sink.displayName);
      return true;
    } catch (Exception e) {
      MediaSaver.abort(ctx, sink);
      say("Gagal menyimpan: " + reason(e));
      return false;
    }
  }

  synchronized void abort(String token) {
    MediaSaver.Sink sink = token == null ? null : open.remove(token);
    if (sink != null) MediaSaver.abort(ctx, sink);
  }

  synchronized void shutdown() {
    for (MediaSaver.Sink sink : open.values()) MediaSaver.abort(ctx, sink);
    open.clear();
    queue.shutdownNow();
  }

  private void say(final String msg) {
    ui.post(() -> Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show());
  }

  private static void copy(InputStream in, OutputStream out) throws IOException {
    byte[] buf = new byte[64 * 1024];
    int n;
    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
  }

  private static boolean isVideo(String kind) {
    return "video".equalsIgnoreCase(kind);
  }

  private static String clean(String s) {
    if (s == null) return "";
    int semi = s.indexOf(';');
    String v = (semi >= 0 ? s.substring(0, semi) : s).trim().toLowerCase(Locale.US);
    return v;
  }

  static String nameFromDisposition(String cd) {
    if (cd == null) return "";
    Matcher m = DISP_STAR.matcher(cd);
    if (m.find()) return decode(m.group(1));
    m = DISP_PLAIN.matcher(cd);
    if (m.find()) return decode(m.group(1));
    return "";
  }

  private static String decode(String s) {
    try {
      return URLDecoder.decode(s.trim(), "UTF-8");
    } catch (Exception e) {
      return s.trim();
    }
  }

  private static String nameFromUrl(String url) {
    try {
      String path = new URL(url).getPath();
      String last = path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
      last = URLDecoder.decode(last, "UTF-8");
      return HAS_EXT.matcher(last).find() ? last : "";
    } catch (Exception e) {
      return "";
    }
  }

  private static String mimeFromUrl(String url) {
    String name = nameFromUrl(url).toLowerCase(Locale.US);
    if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
    if (name.endsWith(".png")) return "image/png";
    if (name.endsWith(".webp")) return "image/webp";
    if (name.endsWith(".gif")) return "image/gif";
    if (name.endsWith(".avif")) return "image/avif";
    if (name.endsWith(".heic")) return "image/heic";
    if (name.endsWith(".mp4") || name.endsWith(".m4v")) return "video/mp4";
    if (name.endsWith(".webm")) return "video/webm";
    if (name.endsWith(".mov")) return "video/quicktime";
    if (name.endsWith(".mkv")) return "video/x-matroska";
    return "";
  }

  private static String extForMime(String mime) {
    String type = clean(mime);
    if (type.equals("image/jpeg")) return "jpg";
    if (type.equals("image/png")) return "png";
    if (type.equals("image/webp")) return "webp";
    if (type.equals("image/gif")) return "gif";
    if (type.equals("image/avif")) return "avif";
    if (type.equals("image/heic")) return "heic";
    if (type.equals("video/mp4")) return "mp4";
    if (type.equals("video/webm")) return "webm";
    if (type.equals("video/quicktime")) return "mov";
    if (type.equals("video/x-matroska")) return "mkv";
    if (type.equals("video/3gpp")) return "3gp";
    return type.startsWith("video/") ? "mp4" : "jpg";
  }

  private static String displayName(String raw, String mime) {
    String s = sanitize(raw);
    if (s.isEmpty()) {
      s = "muse-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
    }
    if (!HAS_EXT.matcher(s).find()) s = s + "." + extForMime(mime);
    return s;
  }

  private static String sanitize(String raw) {
    String s = raw == null ? "" : raw.trim();
    s = s.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").replaceAll("\\s+", " ").trim();
    if (s.startsWith(".")) s = "_" + s.substring(1);
    if (s.length() > 96) {
      int dot = s.lastIndexOf('.');
      String ext = dot > 0 && s.length() - dot <= 6 ? s.substring(dot) : "";
      s = s.substring(0, 96 - ext.length()) + ext;
    }
    return s;
  }

  private static String reason(Throwable e) {
    String msg = e.getMessage();
    if (msg == null || msg.trim().isEmpty()) msg = e.getClass().getSimpleName();
    return msg.length() > 120 ? msg.substring(0, 120) : msg;
  }
}
