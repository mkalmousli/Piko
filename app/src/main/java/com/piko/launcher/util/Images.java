package com.piko.launcher.util;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;

import java.io.InputStream;

/** Memory-safe decoding of images the user picked. Call off the UI thread. */
public final class Images {
    private Images() {
    }

    /** Decodes the image upright and sampled down, but no smaller than the given size; null when unreadable. */
    public static Bitmap decode(ContentResolver resolver, Uri uri, int minWidth, int minHeight) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = resolver.openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, o);
            }
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int degrees = rotation(resolver, uri);
            boolean sideways = degrees % 180 != 0;
            int w = sideways ? o.outHeight : o.outWidth, h = sideways ? o.outWidth : o.outHeight;
            o.inJustDecodeBounds = false;
            o.inSampleSize = Math.max(1, Math.min(w / Math.max(1, minWidth), h / Math.max(1, minHeight)));
            Bitmap b;
            try (InputStream in = resolver.openInputStream(uri)) {
                b = BitmapFactory.decodeStream(in, null, o);
            }
            if (b == null || degrees == 0) return b;
            Matrix m = new Matrix();
            m.postRotate(degrees);
            return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /** Camera photos are often stored sideways with the real orientation in their EXIF data. */
    private static int rotation(ContentResolver resolver, Uri uri) {
        if (android.os.Build.VERSION.SDK_INT < 24) return 0;
        try (InputStream in = resolver.openInputStream(uri)) {
            switch (new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
                case ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case ExifInterface.ORIENTATION_ROTATE_270: return 270;
                default: return 0;
            }
        } catch (Exception e) {
            return 0;
        }
    }
}
