package com.piko.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.widget.Toast;

import com.piko.launcher.core.HomeItem;
import com.piko.launcher.core.HomeLayoutStore;
import com.piko.launcher.core.Prefs;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/**
 * Legacy "com.android.launcher.action.INSTALL_SHORTCUT" broadcast that older apps still send. Any app can
 * send it, so nothing in it is trusted: see {@link #safeTarget}.
 */
public final class InstallShortcutReceiver extends BroadcastReceiver {

    /** Largest side of a stored icon; home icons are drawn at 36dp. */
    private static final int MAX_ICON_PX = 192;
    private static final int MAX_LABEL = 100;
    /** The layout is one preference string that is parsed on every start, so one item may not bloat it. */
    private static final int MAX_TARGET = 32 * 1024;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !"com.android.launcher.action.INSTALL_SHORTCUT".equals(intent.getAction())) return;
        Context app = context.getApplicationContext();
        if (android.os.Build.VERSION.SDK_INT < 11) {
            String[] icon = new String[1];
            place(app, prepare(app, intent, icon), icon[0], mayDuplicate(intent));
            return;
        }
        // Rendering and compressing the icon can take a while; the layout itself is only touched on the UI thread.
        PendingResult pending = goAsync();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String[] icon = new String[1];
            HomeItem item = prepare(app, intent, icon);
            boolean duplicate = mayDuplicate(intent);
            main.post(() -> {
                try {
                    place(app, item, icon[0], duplicate);
                } finally {
                    pending.finish();
                }
            });
        }, "piko-shortcut").start();
    }

    /** Whether the sender accepts a second copy of a shortcut that is already there (the documented default). */
    private static boolean mayDuplicate(Intent intent) {
        try {
            return intent.getBooleanExtra("duplicate", true);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** Reads and checks the request; null when it is unusable. iconFile[0] receives the name of the stored icon. */
    private static HomeItem prepare(Context context, Intent intent, String[] iconFile) {
        try {
            Parcelable extra = intent.getParcelableExtra(Intent.EXTRA_SHORTCUT_INTENT);
            if (!(extra instanceof Intent)) return null;
            Intent target = safeTarget(context, (Intent) extra);
            if (target == null) return null;
            String uri = com.piko.launcher.util.Compat.toUri(target);
            if (uri.length() > MAX_TARGET) return null;
            String name = intent.getStringExtra(Intent.EXTRA_SHORTCUT_NAME);
            iconFile[0] = saveIcon(context, intent);
            HomeItem item = new HomeItem();
            item.type = HomeItem.TYPE_SHORTCUT;
            item.kind = "intent";
            item.data = (iconFile[0] == null ? "" : iconFile[0]) + "\n" + uri;
            item.label = name == null ? "Shortcut" : name.length() > MAX_LABEL ? name.substring(0, MAX_LABEL) : name;
            return item;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /**
     * The intent another app asked for, made safe to start with Piko's identity, or null if it must not be
     * started. Piko may place calls, read contacts and open its own private screens; the app that made the
     * shortcut possibly may not, so it must not get those through the user's tap.
     */
    public static Intent safeTarget(Context context, Intent requested) {
        Intent target = new Intent(requested);
        // Piko must not hand on its own access to a content URI (contacts). Values of
        // FLAG_GRANT_READ/WRITE/PERSISTABLE/PREFIX_URI_PERMISSION, the last two being newer than API 1.
        target.setFlags(target.getFlags() & ~(0x1 | 0x2 | 0x40 | 0x80));
        Intent selector = android.os.Build.VERSION.SDK_INT >= 15 ? target.getSelector() : null;
        if (isCall(target.getAction()) || (selector != null && isCall(selector.getAction()))) {
            // Show the number in the dialer instead of calling it.
            return target.getData() == null ? null : new Intent(Intent.ACTION_DIAL, target.getData());
        }
        // The system chooser starts the intent wrapped inside it on behalf of its caller, i.e. Piko.
        if (Intent.ACTION_CHOOSER.equals(target.getAction())
                || (target.getComponent() != null && "android".equals(target.getComponent().getPackageName()))) return null;
        ResolveInfo resolved = context.getPackageManager().resolveActivity(target, PackageManager.MATCH_DEFAULT_ONLY);
        ActivityInfo activity = resolved == null ? null : resolved.activityInfo;
        if (activity == null) {
            // Possibly just hidden by package visibility; other apps' private screens stay closed to Piko anyway.
            return target.getComponent() != null && context.getPackageName().equals(target.getComponent().getPackageName())
                    ? null : target;
        }
        if (activity.permission != null) return null;
        return context.getPackageName().equals(activity.packageName) && !activity.exported ? null : target;
    }

    private static boolean isCall(String action) {
        return Intent.ACTION_CALL.equals(action) || "android.intent.action.CALL_PRIVILEGED".equals(action)
                || "android.intent.action.CALL_EMERGENCY".equals(action);
    }

    /** Stores the icon the request carries or points to; null if there is none that can be used. */
    private static String saveIcon(Context context, Intent intent) {
        File file = null;
        try {
            Bitmap icon = null;
            Parcelable extra = intent.getParcelableExtra(Intent.EXTRA_SHORTCUT_ICON);
            if (extra instanceof Bitmap) {
                Bitmap b = (Bitmap) extra;
                // Hardware bitmaps cannot be drawn on a normal canvas.
                Bitmap soft = android.os.Build.VERSION.SDK_INT >= 26 && b.getConfig() == Bitmap.Config.HARDWARE
                        ? b.copy(Bitmap.Config.ARGB_8888, false) : b;
                Bitmap out = blank(soft.getWidth(), soft.getHeight());
                new Canvas(out).drawBitmap(soft, null, new Rect(0, 0, out.getWidth(), out.getHeight()),
                        new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
                icon = out;
            } else {
                Parcelable res = intent.getParcelableExtra(Intent.EXTRA_SHORTCUT_ICON_RESOURCE);
                if (res instanceof Intent.ShortcutIconResource) {
                    Intent.ShortcutIconResource r = (Intent.ShortcutIconResource) res;
                    Resources apkRes = context.getPackageManager().getResourcesForApplication(r.packageName);
                    android.graphics.drawable.Drawable d = com.piko.launcher.util.Compat.drawable(apkRes,
                            apkRes.getIdentifier(r.resourceName, null, null));
                    icon = blank(d.getIntrinsicWidth(), d.getIntrinsicHeight());
                    d.setBounds(0, 0, icon.getWidth(), icon.getHeight());
                    d.draw(new Canvas(icon));
                }
            }
            if (icon == null) return null;
            String name = "shortcut_" + System.nanoTime() + ".png";
            file = new File(context.getFilesDir(), name);
            try (FileOutputStream out = new FileOutputStream(file)) {
                icon.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            return name;
        } catch (Exception | OutOfMemoryError e) {
            // The shortcut works without its icon.
            if (file != null) file.delete();
            return null;
        }
    }

    /** An empty bitmap with the given proportions, no side longer than MAX_ICON_PX. */
    private static Bitmap blank(int width, int height) {
        int w = width > 0 ? width : MAX_ICON_PX, h = height > 0 ? height : MAX_ICON_PX;
        float scale = Math.min(1f, MAX_ICON_PX / (float) Math.max(w, h));
        return Bitmap.createBitmap(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), Bitmap.Config.ARGB_8888);
    }

    private static void place(Context context, HomeItem item, String iconFile, boolean mayDuplicate) {
        boolean added = false;
        try {
            if (item != null) {
                HomeLayoutStore store = HomeLayoutStore.get(context);
                List<HomeItem> items = store.loadAll();
                if (!mayDuplicate && contains(items, item)) return;
                Prefs prefs = Prefs.get(context);
                if (PinShortcutActivity.assignFreeCell(prefs, items, item)) {
                    items.add(item);
                    store.saveAll(items);
                    prefs.bumpLayoutRevision();
                    added = true;
                }
            }
            Toast.makeText(context, added ? item.label + " added" : context.getString(R.string.widget_add_failed),
                    Toast.LENGTH_SHORT).show();
        } catch (RuntimeException ignored) {
            // Nothing in a broadcast from another app may take the launcher down.
        } finally {
            if (!added && iconFile != null) new File(context.getFilesDir(), iconFile).delete();
        }
    }

    private static boolean contains(List<HomeItem> items, HomeItem item) {
        String target = item.data.substring(item.data.indexOf('\n') + 1);
        for (HomeItem it : items) {
            if (it.type == HomeItem.TYPE_SHORTCUT && "intent".equals(it.kind) && it.data != null
                    && it.data.substring(it.data.indexOf('\n') + 1).equals(target)) return true;
        }
        return false;
    }
}
