package com.piko.launcher.ui.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.piko.launcher.R;
import com.piko.launcher.core.AppCustomizationStore;
import com.piko.launcher.core.AppInfo;
import com.piko.launcher.core.Prefs;
import com.piko.launcher.core.HomeItem;
import com.piko.launcher.core.IconCache;

/** Builds the app-icon child views placed inside a {@link HomeGridLayout}. */
public final class HomeIconViewFactory {

    private HomeIconViewFactory() {
    }

    public static View createAppIcon(Context context, HomeItem item) {
        View view = LayoutInflater.from(context).inflate(R.layout.view_home_icon, null, false);
        ImageView icon = view.findViewById(R.id.icon);
        TextView label = view.findViewById(R.id.label);
        String key = item.packageName + "/" + item.activityName;
        AppCustomizationStore store = AppCustomizationStore.get(context);
        AppCustomizationStore.Entry custom = store.get(key);
        label.setText(custom != null && custom.label != null && !com.piko.launcher.util.Compat.isEmpty(custom.label.trim()) ? custom.label : item.label);
        label.setVisibility(applyLabelVisibility(context, item) ? View.GONE : View.VISIBLE);

        int sizePx = (int) (36 * context.getResources().getDisplayMetrics().density);
        AppInfo synthetic = new AppInfo(item.packageName, item.activityName, item.label, "",
                custom != null ? custom.iconPath : null);
        IconCache.get(context).load(synthetic, icon, sizePx);

        view.setTag(item);
        return view;
    }

    /** Drawable for a pinned-shortcut kind; shared with the search rows so both look identical. */
    public static int iconForKind(String kind) {
        switch (kind) {
            case "call": return R.drawable.ic_call;
            case "sms": return R.drawable.ic_sms;
            case "wa": return R.drawable.ic_chat;
            case "wacall": return R.drawable.ic_call;
            case "contact": return R.drawable.ic_info;
            case "copy": return R.drawable.ic_copy;
            case "web": case "url": return R.drawable.ic_globe;
            case "addcontact": case "addemail": return R.drawable.ic_person_add;
            case "email": return R.drawable.ic_mail;
            case "copyemail": return R.drawable.ic_copy;
            default: return R.drawable.ic_bolt;
        }
    }

    private static View chipIcon(Context context, HomeItem item, int iconRes) {
        View view = LayoutInflater.from(context).inflate(R.layout.view_home_icon, null, false);
        ImageView icon = view.findViewById(R.id.icon);
        TextView label = view.findViewById(R.id.label);
        float d = context.getResources().getDisplayMetrics().density;
        int pad = (int) (8 * d);
        icon.setBackgroundResource(R.drawable.bg_shortcut_chip);
        icon.setPadding(pad, pad, pad, pad);
        icon.setImageResource(iconRes);
        label.setText(item.label);
        label.setVisibility(Prefs.get(context).hideAllLabels() ? View.GONE : View.VISIBLE);
        view.setTag(item);
        return view;
    }

    public static View createShortcut(Context context, HomeItem item) {
        View view = chipIcon(context, item, iconForKind(item.kind));
        String file = item.iconPath;
        if (file == null && "intent".equals(item.kind)) {
            int nl = item.data.indexOf('\n');
            if (nl > 0) file = new java.io.File(context.getFilesDir(), item.data.substring(0, nl)).getPath();
        }
        boolean pin = "pin".equals(item.kind);
        if (file != null || pin) loadIcon(context.getApplicationContext(), view.findViewById(R.id.icon), file, pin ? item.data : null);
        return view;
    }

    /** Decoded shortcut icons; a page rebuild reuses them instead of reading every file again. */
    private static final com.piko.launcher.util.LruCache<String, Bitmap> icons = new com.piko.launcher.util.LruCache<>(64);
    private static final java.util.concurrent.ExecutorService loader = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    /** Replaces the kind's chip with the icon file, or else the pinned shortcut's own icon, once decoded. */
    private static void loadIcon(Context app, ImageView icon, String file, String pinData) {
        String key = file + "\n" + pinData;
        Bitmap cached = icons.get(key);
        if (cached != null) {
            showIcon(app, icon, cached);
            // The owning app may have changed a pinned icon since, so that one is still refreshed below.
            if (pinData == null) return;
        }
        int sizePx = Math.max(1, (int) (36 * app.getResources().getDisplayMetrics().density));
        loader.execute(() -> {
            Bitmap b = null;
            try {
                if (file != null) b = decodeFile(file, sizePx);
                if (b == null && pinData != null) b = pinnedIcon(app, pinData, sizePx);
            } catch (Exception | OutOfMemoryError ignored) {
            }
            if (b == null) return;
            icons.put(key, b);
            Bitmap result = b;
            main.post(() -> showIcon(app, icon, result));
        });
    }

    private static void showIcon(Context app, ImageView icon, Bitmap b) {
        com.piko.launcher.util.Compat.setBackground(icon, null);
        icon.setPadding(0, 0, 0, 0);
        icon.setImageDrawable(com.piko.launcher.util.Compat.bitmapDrawable(app.getResources(), b));
    }

    /** Reads an icon file at roughly the size it is shown, whatever size it was saved at. */
    private static Bitmap decodeFile(String path, int sizePx) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int side = Math.min(o.outWidth, o.outHeight);
        if (side <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (side / (o.inSampleSize * 2) >= sizePx) o.inSampleSize *= 2;
        return BitmapFactory.decodeFile(path, o);
    }

    /** The icon another app supplied for a pinned shortcut (data is "package\nid"), or null. */
    private static Bitmap pinnedIcon(Context context, String data, int sizePx) {
        if (android.os.Build.VERSION.SDK_INT < 25) return null;
        try {
            android.content.pm.LauncherApps apps = (android.content.pm.LauncherApps) context.getSystemService(Context.LAUNCHER_APPS_SERVICE);
            int nl = data.indexOf('\n');
            android.content.pm.LauncherApps.ShortcutQuery q = new android.content.pm.LauncherApps.ShortcutQuery()
                    .setPackage(data.substring(0, nl))
                    .setShortcutIds(java.util.Collections.singletonList(data.substring(nl + 1)))
                    .setQueryFlags(android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                            | android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
                            | android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST);
            java.util.List<android.content.pm.ShortcutInfo> list = apps.getShortcuts(q, android.os.Process.myUserHandle());
            if (list == null || com.piko.launcher.util.Compat.isEmpty(list)) return null;
            android.graphics.drawable.Drawable d = apps.getShortcutIconDrawable(list.get(0), context.getResources().getDisplayMetrics().densityDpi);
            if (d == null) return null;
            Bitmap b = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, sizePx, sizePx);
            d.draw(new android.graphics.Canvas(b));
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    public static View createFolder(Context context, HomeItem item) {
        return chipIcon(context, item, R.drawable.ic_folder);
    }

    /** True when the label should be hidden: globally, or for this app specifically. */
    public static boolean applyLabelVisibility(Context context, HomeItem item) {
        return Prefs.get(context).hideAllLabels()
                || AppCustomizationStore.get(context).hidesLabel(item.packageName + "/" + item.activityName);
    }
}
