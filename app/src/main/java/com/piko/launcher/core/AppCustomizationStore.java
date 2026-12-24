package com.piko.launcher.core;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-app overrides the user set from the "Edit app" screen: a rename, extra
 * search-only tags, and/or a custom icon file path. Keyed by
 * {@link AppInfo#key()} so overrides survive package updates.
 */
public final class AppCustomizationStore {

    private static final String FILE = "piko_app_customization";

    private final SharedPreferences sp;
    /** Parsed entries, valid as long as {@link Parsed#raw} is what the preferences hold. */
    private final Map<String, Parsed> parsed = new HashMap<>();

    private static AppCustomizationStore instance;

    private AppCustomizationStore(Context context) {
        sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static synchronized AppCustomizationStore get(Context context) {
        if (instance == null) instance = new AppCustomizationStore(context.getApplicationContext());
        return instance;
    }

    public static final class Entry {
        public String label;
        public String tags = "";
        public String iconPath;
        public boolean hideLabel;
    }

    private static final class Parsed {
        final String raw;
        final Entry entry;

        Parsed(String raw, Entry entry) {
            this.raw = raw;
            this.entry = entry;
        }
    }

    /** Null when the app isn't customised. The entry is shared: treat it as read-only. */
    public synchronized Entry get(String key) {
        String raw = sp.getString(key, null);
        if (raw == null) return null;
        Parsed known = parsed.get(key);
        if (known != null && known.raw.equals(raw)) return known.entry;
        Entry entry = parse(raw);
        parsed.put(key, new Parsed(raw, entry));
        return entry;
    }

    private static Entry parse(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            Entry e = new Entry();
            e.label = o.optString("label", null);
            e.tags = o.optString("tags", "");
            e.iconPath = o.optString("iconPath", null);
            e.hideLabel = o.optBoolean("hideLabel", false);
            return e;
        } catch (JSONException e) {
            return null;
        }
    }

    public void save(String key, String label, String tags, String iconPath) {
        Entry old = get(key);
        save(key, label, tags, iconPath, old != null && old.hideLabel);
    }

    public boolean hidesLabel(String key) {
        Entry e = get(key);
        return e != null && e.hideLabel;
    }

    public void setHideLabel(String key, boolean hide) {
        Entry e = get(key);
        if (e == null) save(key, null, "", null, hide);
        else save(key, e.label, e.tags, e.iconPath, hide);
    }

    public void save(String key, String label, String tags, String iconPath, boolean hideLabel) {
        JSONObject o = new JSONObject();
        try {
            if (hideLabel) o.put("hideLabel", true);
            if (label != null) o.put("label", label);
            o.put("tags", tags == null ? "" : tags);
            if (iconPath != null) o.put("iconPath", iconPath);
        } catch (JSONException ignored) {
        }
        com.piko.launcher.util.Compat.apply(sp.edit().putString(key, o.toString()));
    }

    public void clear(String key) {
        com.piko.launcher.util.Compat.apply(sp.edit().remove(key));
    }

    /** Applies any stored override to a freshly-indexed app, leaving unmodified apps untouched. */
    public AppInfo applyTo(AppInfo raw) {
        Entry e = get(raw.key());
        if (e == null) return raw;
        String label = e.label != null && !com.piko.launcher.util.Compat.isEmpty(e.label.trim()) ? e.label : raw.label;
        return new AppInfo(raw.packageName, raw.activityName, label, e.tags, e.iconPath);
    }

    public List<AppInfo> applyAll(List<AppInfo> rawApps) {
        List<AppInfo> result = new ArrayList<>(rawApps.size());
        for (AppInfo app : rawApps) result.add(applyTo(app));
        return result;
    }
}
