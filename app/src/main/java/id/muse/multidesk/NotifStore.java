package id.muse.multidesk;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

// Pending approval / access requests collected per account. One JSON object keyed
// by account id, so the unified inbox can read every account without touching
// the WebView cookie jar.
final class NotifStore {
  private static final String KEY = "notifs";

  private final SharedPreferences prefs;

  NotifStore(SharedPreferences prefs) {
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

  void replace(int accountId, JSONArray items) {
    JSONObject obj = all();
    try {
      obj.put(String.valueOf(accountId), items);
    } catch (Exception ignored) {
    }
    write(obj);
  }

  void clearAccount(int accountId) {
    replace(accountId, new JSONArray());
  }

  int total() {
    JSONObject obj = all();
    int n = 0;
    java.util.Iterator<String> keys = obj.keys();
    while (keys.hasNext()) {
      JSONArray a = obj.optJSONArray(keys.next());
      if (a != null) n += a.length();
    }
    return n;
  }
}
