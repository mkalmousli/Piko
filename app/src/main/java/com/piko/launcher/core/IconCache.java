package com.piko.launcher.core;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import com.piko.launcher.util.LruCache;
import android.widget.ImageView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Memory-cached, size-normalised app icon loader. Icons are decoded off the
 * UI thread and delivered back only if the target ImageView still wants that
 * exact icon (list rows get recycled while a load is in flight). Requests for
 * an icon already being decoded join that decode.
 */
public final class IconCache {

    private static IconCache instance;

    private final Context appContext;
    private final LruCache<String, Bitmap> memoryCache;
    private final ExecutorService executor = Executors.newFixedThreadPool(3);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /** Decodes queued or running, by cache key; also the lock for everything about them. */
    private final Map<String, Job> jobs = new HashMap<>();
    /** What each live view shows, so an updated app's icon can be refreshed in place. Main thread only. */
    private final Map<ImageView, Bound> bound = new WeakHashMap<>();

    private static final class Job {
        final List<ImageView> targets = new ArrayList<>(2);
        /** The icon changed while it was being decoded. */
        boolean stale;
    }

    private static final class Bound {
        final AppInfo app;
        final int sizePx;
        final String key;

        Bound(AppInfo app, int sizePx, String key) {
            this.app = app;
            this.sizePx = sizePx;
            this.key = key;
        }
    }

    private IconCache(Context context) {
        this.appContext = context.getApplicationContext();
        int maxKb = (int) Math.min(Runtime.getRuntime().maxMemory() / 1024 / 8, 64 * 1024);
        memoryCache = new LruCache<String, Bitmap>(maxKb) {
            @Override
            protected int sizeOf(String key, Bitmap bitmap) {
                return Math.max(1, bitmap.getRowBytes() * bitmap.getHeight() / 1024);
            }
        };
    }

    public static synchronized IconCache get(Context context) {
        if (instance == null) instance = new IconCache(context);
        return instance;
    }

    public void load(AppInfo app, ImageView target, int sizePx) {
        String key = app.key() + "@" + sizePx + "~" + Prefs.get(appContext).iconPack() + (app.customIconPath != null ? "#" + app.customIconPath : "");
        boolean sameIcon = key.equals(target.getTag());
        bound.put(target, new Bound(app, sizePx, key));

        Bitmap cached = memoryCache.get(key);
        if (cached != null) {
            target.setTag(key);
            show(target, cached);
            return;
        }

        // A view already on this icon keeps what it shows until the new decode lands, instead of flashing.
        if (!sameIcon || target.getDrawable() == null) {
            target.setImageResource(com.piko.launcher.R.drawable.ic_placeholder_app);
        }
        synchronized (jobs) {
            target.setTag(key);
            Job job = jobs.get(key);
            if (job != null) {
                if (!job.targets.contains(target)) job.targets.add(target);
                return;
            }
            job = new Job();
            job.targets.add(target);
            jobs.put(key, job);
        }
        executor.execute(() -> run(key, app, sizePx));
    }

    private static void show(ImageView target, Bitmap bitmap) {
        Drawable current = target.getDrawable();
        if (current instanceof BitmapDrawable && ((BitmapDrawable) current).getBitmap() == bitmap) return;
        target.setImageBitmap(bitmap);
    }

    private void run(String key, AppInfo app, int sizePx) {
        while (true) {
            synchronized (jobs) {
                Job job = jobs.get(key);
                if (!isWanted(job, key)) {   // scrolled past already
                    jobs.remove(key);
                    return;
                }
                job.stale = false;
            }
            Bitmap bitmap = decode(app, sizePx);
            List<ImageView> targets;
            synchronized (jobs) {
                Job job = jobs.get(key);
                if (job.stale) continue;
                jobs.remove(key);
                targets = job.targets;
                if (bitmap != null) memoryCache.put(key, bitmap);
            }
            if (bitmap == null) return;
            mainHandler.post(() -> {
                for (ImageView target : targets) if (key.equals(target.getTag())) show(target, bitmap);
            });
            return;
        }
    }

    private static boolean isWanted(Job job, String key) {
        for (ImageView target : job.targets) if (key.equals(target.getTag())) return true;
        return false;
    }

    /** Forgets icons whose {@link AppInfo#key()} starts with the prefix; null forgets all of them. */
    public void evict(String appKeyPrefix) {
        synchronized (jobs) {
            for (Map.Entry<String, Job> e : jobs.entrySet()) {
                if (appKeyPrefix == null || e.getKey().startsWith(appKeyPrefix)) e.getValue().stale = true;
            }
            if (appKeyPrefix == null) {
                memoryCache.evictAll();
                return;
            }
            for (String key : memoryCache.keys()) if (key.startsWith(appKeyPrefix)) memoryCache.remove(key);
        }
    }

    /** Main thread. Drops a changed package's icons (every icon if it is the icon pack) and redraws them where shown. */
    void onPackageChanged(String packageName, boolean removed) {
        boolean isPack = packageName.equals(Prefs.get(appContext).iconPack());
        IconPacks.get(appContext).invalidate(packageName);
        String prefix = isPack ? null : packageName + "/";
        evict(prefix);
        if (removed && !isPack) return;
        for (Map.Entry<ImageView, Bound> e : new ArrayList<>(bound.entrySet())) {
            ImageView view = e.getKey();
            Bound b = e.getValue();
            if (view != null && b.key.equals(view.getTag()) && (isPack || b.key.startsWith(prefix))) load(b.app, view, b.sizePx);
        }
    }

    private Bitmap decode(AppInfo app, int sizePx) {
        try {
            if (app.customIconPath != null) {
                Bitmap custom = decodeCustomIcon(app.customIconPath, sizePx);
                if (custom != null) return custom;
            }
            Drawable packed = IconPacks.get(appContext).iconFor(app.packageName, app.activityName);
            if (packed != null) return toBitmap(packed, sizePx);
            PackageManager pm = appContext.getPackageManager();
            Drawable drawable = pm.getActivityIcon(new android.content.ComponentName(app.packageName, app.activityName));
            return toBitmap(drawable, sizePx);
        } catch (Exception e) {
            return null;
        } catch (OutOfMemoryError e) {
            memoryCache.evictAll();
            return null;
        }
    }

    private Bitmap decodeCustomIcon(String path, int sizePx) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, opts);
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = 1;
        while (Math.min(opts.outWidth, opts.outHeight) / (opts.inSampleSize * 2) >= sizePx) opts.inSampleSize *= 2;
        Bitmap decoded = BitmapFactory.decodeFile(path, opts);
        if (decoded == null) return null;
        // Fit inside the square: a picked photo is rarely square itself.
        float scale = (float) sizePx / Math.max(decoded.getWidth(), decoded.getHeight());
        float w = decoded.getWidth() * scale, h = decoded.getHeight() * scale;
        Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        new Canvas(bitmap).drawBitmap(decoded, null,
                new RectF((sizePx - w) / 2, (sizePx - h) / 2, (sizePx + w) / 2, (sizePx + h) / 2),
                new Paint(Paint.FILTER_BITMAP_FLAG));
        decoded.recycle();
        return bitmap;
    }

    private Bitmap toBitmap(Drawable drawable, int sizePx) {
        Bitmap bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        drawable.setBounds(0, 0, sizePx, sizePx);
        drawable.draw(canvas);
        return bitmap;
    }
}
