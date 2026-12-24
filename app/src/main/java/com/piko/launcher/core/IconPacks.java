package com.piko.launcher.core;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.graphics.drawable.Drawable;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Discovers ADW/Nova/Apex-style icon packs and resolves per-app icons from their appfilter.xml. */
public final class IconPacks {

    public static final class Pack {
        public final String packageName;
        public final String label;

        Pack(String packageName, String label) {
            this.packageName = packageName;
            this.label = label;
        }
    }

    private static final String[] ACTIONS = {
            "org.adw.launcher.THEMES", "com.novalauncher.THEME",
            "com.fede.launcher.THEME_ICONPACK", "com.anddoes.launcher.THEME"};

    private static IconPacks instance;

    private final Context context;
    private String loadedPack;
    private Resources packResources;
    private Map<String, String> mapping = new HashMap<>();

    private IconPacks(Context context) {
        this.context = context.getApplicationContext();
    }

    public static synchronized IconPacks get(Context context) {
        if (instance == null) instance = new IconPacks(context);
        return instance;
    }

    public List<Pack> installed() {
        PackageManager pm = context.getPackageManager();
        Map<String, Pack> found = new LinkedHashMap<>();
        for (String action : ACTIONS) {
            for (ResolveInfo ri : pm.queryIntentActivities(new Intent(action), 0)) {
                String pkg = ri.activityInfo.packageName;
                if (!found.containsKey(pkg)) found.put(pkg, new Pack(pkg, String.valueOf(ri.loadLabel(pm))));
            }
        }
        return new ArrayList<>(found.values());
    }

    /** The pack's drawable for a component, or null when no pack is selected or it doesn't theme this app. */
    public Drawable iconFor(String pkg, String activity) {
        String selected, name;
        Resources res;
        synchronized (this) {
            selected = select();
            if (selected == null) return null;
            res = packResources;
            name = mapping.get(pkg + "/" + activity);
            if (name == null) name = mapping.get(pkg + "/");
        }
        // Decoding happens outside the lock so several icons can load at once.
        return name == null ? null : drawable(res, name, selected);
    }

    /** Loads the selected pack if needed; its package name, or null when there is none to use. */
    private String select() {
        String selected = Prefs.get(context).iconPack();
        if (com.piko.launcher.util.Compat.isEmpty(selected)) return null;
        if (!selected.equals(loadedPack)) load(selected);
        return packResources == null ? null : selected;
    }

    private static Drawable drawable(Resources res, String name, String pack) {
        int id = res.getIdentifier(name, "drawable", pack);
        if (id == 0) return null;
        try {
            return com.piko.launcher.util.Compat.drawable(res, id);
        } catch (Resources.NotFoundException e) {
            return null;
        }
    }

    /** The package was installed, updated or removed: if it is the loaded pack, read it again next time. */
    synchronized void invalidate(String pkg) {
        if (pkg.equals(loadedPack)) loadedPack = null;
    }

    /** Every distinct drawable name the selected pack themes, sorted; empty when no pack is selected. */
    public synchronized List<String> drawableNames() {
        if (select() == null) return new ArrayList<>();
        return new ArrayList<>(new java.util.TreeSet<>(mapping.values()));
    }

    public Drawable drawableByName(String name) {
        String selected;
        Resources res;
        synchronized (this) {
            selected = select();
            if (selected == null) return null;
            res = packResources;
        }
        return drawable(res, name, selected);
    }

    private void load(String pack) {
        loadedPack = pack;
        packResources = null;
        mapping = new HashMap<>();
        try {
            packResources = context.getPackageManager().getResourcesForApplication(pack);
            int xmlId = packResources.getIdentifier("appfilter", "xml", pack);
            if (xmlId != 0) {
                XmlResourceParser xml = packResources.getXml(xmlId);
                try {
                    parse(xml);
                } finally {
                    xml.close();
                }
            } else {
                try (InputStream in = packResources.getAssets().open("appfilter.xml")) {
                    XmlPullParser xml = XmlPullParserFactory.newInstance().newPullParser();
                    xml.setInput(in, null);
                    parse(xml);
                }
            }
        } catch (Exception e) {
            // A syntax error halfway through still leaves the icons read before it usable.
            if (mapping.isEmpty()) packResources = null;
        }
    }

    private void parse(XmlPullParser xml) throws Exception {
        for (int ev = xml.getEventType(); ev != XmlPullParser.END_DOCUMENT; ev = xml.next()) {
            if (ev != XmlPullParser.START_TAG || !"item".equals(xml.getName())) continue;
            String component = xml.getAttributeValue(null, "component");
            String drawable = xml.getAttributeValue(null, "drawable");
            if (component == null || drawable == null) continue;
            // Format: ComponentInfo{com.pkg/com.pkg.Activity}
            int open = component.indexOf('{'), close = component.lastIndexOf('}');
            if (open < 0 || close < open) continue;
            String ci = component.substring(open + 1, close);
            int slash = ci.indexOf('/');
            if (slash < 0) continue;
            String pkg = ci.substring(0, slash), act = ci.substring(slash + 1);
            if (act.startsWith(".")) act = pkg + act;
            mapping.put(pkg + "/" + act, drawable);
            if (!mapping.containsKey(pkg + "/")) mapping.put(pkg + "/", drawable);
        }
    }
}
