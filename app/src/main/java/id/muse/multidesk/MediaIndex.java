package id.muse.multidesk;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

// Media links collected from every account by the cross-account scan. One JSON
// array per account id, unioned on every scan so older finds stay available
// even after the chat page has scrolled on.
final class MediaIndex {
  private static final String KEY = "media_index";
  private static final int MAX_PER_ACCOUNT = 150;

  private final SharedPreferences prefs;

  MediaIndex(SharedPreferences prefs) {
    this.prefs = prefs;
  }

  private JSONObject all() {
    try {
      return new JSONObject(prefs.getString(KEY, "{}"));
    } catch (Exception e) {
      return new JSONObject();
    }
  }

  private void write(JSONObject obj) {
    prefs.edit().putString(KEY, obj.toString()).apply();
  }

  JSONArray list(int accountId) {
    JSONArray a = all().optJSONArray(String.valueOf(accountId));
    return a == null ? new JSONArray() : a;
  }

  void merge(int accountId, JSONArray found) {
    if (found == null || found.length() == 0) return;
    JSONObject root = all();
    JSONArray current = root.optJSONArray(String.valueOf(accountId));
    if (current == null) current = new JSONArray();
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < current.length(); i++) {
      JSONObject o = current.optJSONObject(i);
      if (o != null) seen.add(o.optString("url", ""));
    }
    long now = System.currentTimeMillis();
    for (int i = 0; i < found.length(); i++) {
      JSONObject o = found.optJSONObject(i);
      if (o == null) continue;
      String url = o.optString("url", "");
      if (url.isEmpty() || seen.contains(url)) continue;
      seen.add(url);
      try {
        o.put("t", now);
        current.put(o);
      } catch (Exception ignored) {
      }
    }
    if (current.length() > MAX_PER_ACCOUNT) {
      JSONArray trimmed = new JSONArray();
      for (int i = current.length() - MAX_PER_ACCOUNT; i < current.length(); i++) {
        trimmed.put(current.opt(i));
      }
      current = trimmed;
    }
    try {
      root.put(String.valueOf(accountId), current);
    } catch (Exception ignored) {
    }
    write(root);
  }

  void clearAccount(int accountId) {
    JSONObject root = all();
    try {
      root.put(String.valueOf(accountId), new JSONArray());
    } catch (Exception ignored) {
    }
    write(root);
  }

  int total() {
    JSONObject root = all();
    int n = 0;
    Iterator<String> keys = root.keys();
    while (keys.hasNext()) {
      JSONArray a = root.optJSONArray(keys.next());
      if (a != null) n += a.length();
    }
    return n;
  }
}
