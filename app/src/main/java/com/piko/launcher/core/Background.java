package com.piko.launcher.core;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.WindowManager;

import com.piko.launcher.util.Compat;

/** Builds the home background (solid, gradient, system wallpaper or image) from {@link Prefs}. */
public final class Background {

    /** The decoded background image; kept so that rebuilding the home screen doesn't decode it again. */
    private static volatile Image cached;

    private static final class Image {
        final String path;
        final Bitmap bitmap;

        Image(String path, Bitmap bitmap) {
            this.path = path;
            this.bitmap = bitmap;
        }
    }

    private Background() {}

    /** Decodes the background image, if one is set, on a worker thread so {@link #apply} finds it ready. */
    public static void preload(android.content.Context context) {
        Prefs prefs = Prefs.get(context);
        if (prefs.bgMode() != Prefs.BG_IMAGE || prefs.bgImage() == null) return;
        String path = prefs.bgImage();
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        new Thread(() -> image(path, dm)).start();
    }

    /** Decodes the background image if it isn't cached, so call it off the UI thread when that matters. */
    public static Drawable build(Prefs prefs) {
        return build(prefs.bgMode(), prefs.bgColor1(), prefs.bgColor2(), prefs.bgAngle(), prefs.bgImage(), prefs.bgDim());
    }

    /** The drawable for the given settings, or null for the default background. */
    public static Drawable build(int mode, int c1, int c2, int angle, String path, int dimPercent) {
        int dim = Math.max(0, dimPercent) * 255 / 100;
        // The darkening is folded into the colours so the screen is painted once, not twice.
        switch (mode) {
            case Prefs.BG_COLOR:
                return new ColorDrawable(darken(c1, dim));
            case Prefs.BG_GRADIENT:
                return new GradientDrawable(orientation(angle), new int[]{darken(c1, dim), darken(c2, dim)});
            case Prefs.BG_IMAGE: {
                Bitmap b = path == null ? null : image(path, android.content.res.Resources.getSystem().getDisplayMetrics());
                if (b == null) return new ColorDrawable(darken(c1, dim));
                Drawable d = Compat.bitmapDrawable(null, b);
                if (dim > 0) d.setColorFilter(Color.argb(dim, 0, 0, 0), PorterDuff.Mode.SRC_ATOP);
                return d;
            }
            case Prefs.BG_WALLPAPER:
                // Windows can only show the wallpaper from Android 2.0 on.
                return android.os.Build.VERSION.SDK_INT >= 5 ? new ColorDrawable(Color.argb(dim, 0, 0, 0)) : null;
            default:
                return null;
        }
    }

    private static int darken(int color, int dim) {
        return Color.argb(Color.alpha(color), Color.red(color) * (255 - dim) / 255,
                Color.green(color) * (255 - dim) / 255, Color.blue(color) * (255 - dim) / 255);
    }

    private static boolean isCached(String path) {
        Image i = cached;
        return i != null && path.equals(i.path);
    }

    /** The image sampled down to roughly screen size; null when missing, corrupt or too big for memory. */
    private static Bitmap image(String path, DisplayMetrics dm) {
        Image hit = cached;
        if (hit != null && path.equals(hit.path)) return hit.bitmap;
        return decode(path, dm);
    }

    /** Synchronized so that a preload and a build of the same image decode it only once. */
    private static synchronized Bitmap decode(String path, DisplayMetrics dm) {
        Image hit = cached;
        if (hit != null && path.equals(hit.path)) return hit.bitmap;
        cached = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int sw = Math.min(dm.widthPixels, dm.heightPixels), sh = Math.max(dm.widthPixels, dm.heightPixels);
            o.inJustDecodeBounds = false;
            o.inSampleSize = Math.max(1, Math.min(o.outWidth / Math.max(1, sw), o.outHeight / Math.max(1, sh)));
            Bitmap b = null;
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                // Lives in graphics memory only: no copy on the Java side and no upload on the first frame.
                o.inPreferredConfig = Bitmap.Config.HARDWARE;
                try {
                    b = BitmapFactory.decodeFile(path, o);
                } catch (RuntimeException ignored) {
                }
                o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            }
            if (b == null) b = BitmapFactory.decodeFile(path, o);
            if (b != null) cached = new Image(path, b);
            return b;
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    private static GradientDrawable.Orientation orientation(int angle) {
        switch (angle) {
            case 1: return GradientDrawable.Orientation.TL_BR;
            case 2: return GradientDrawable.Orientation.LEFT_RIGHT;
            case 3: return GradientDrawable.Orientation.BL_TR;
            default: return GradientDrawable.Orientation.TOP_BOTTOM;
        }
    }

    /** Applies the configured background to the activity window and root view. */
    public static void apply(Activity activity, View root, Prefs prefs) {
        int mode = prefs.bgMode();
        String path = prefs.bgImage();
        boolean image = mode == Prefs.BG_IMAGE && path != null;
        if (!image) cached = null;
        if (image && !isCached(path)) {
            // Keep the first frame fast: it shows the theme's plain background until the image is decoded.
            Handler main = new Handler(Looper.getMainLooper());
            new Thread(() -> {
                Drawable d = build(prefs);
                main.post(() -> {
                    if (!activity.isFinishing() && d != null) activity.getWindow().setBackgroundDrawable(d);
                });
            }).start();
        } else {
            Drawable bg = build(prefs);
            if (bg == null) {
                // The theme's window background is the same colour, so painting the root too would be overdraw.
                Compat.setBackground(root, null);
                return;
            }
            if (mode == Prefs.BG_WALLPAPER) activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
            // The window background fills the whole screen, so the system bars (made transparent) show it too.
            activity.getWindow().setBackgroundDrawable(bg);
        }
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            activity.getWindow().setStatusBarColor(Color.TRANSPARENT);
            activity.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) activity.getWindow().setNavigationBarContrastEnforced(false);
        Compat.setBackground(root, null);
    }
}
