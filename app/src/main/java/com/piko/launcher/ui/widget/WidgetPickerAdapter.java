package com.piko.launcher.ui.widget;

import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseExpandableListAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import com.piko.launcher.R;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Groups installed widget providers by owning app; each child row shows a live preview. */
@android.annotation.TargetApi(16)
public final class WidgetPickerAdapter extends BaseExpandableListAdapter {

    private final Context context;
    private List<WidgetProviderGroup> groups = new ArrayList<>();
    private final ConcurrentHashMap<String, String> labels = new ConcurrentHashMap<>();
    private final com.piko.launcher.util.LruCache<String, Bitmap> images = new com.piko.launcher.util.LruCache<>(96);
    private final ExecutorService loader = Executors.newFixedThreadPool(2);
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    public WidgetPickerAdapter(Context context) {
        this.context = context;
    }

    /** Widget label, loaded once per provider (safe to call from any thread). */
    public String label(AppWidgetProviderInfo info) {
        String key = info.provider.flattenToString();
        String l = labels.get(key);
        if (l == null) {
            try {
                l = android.os.Build.VERSION.SDK_INT >= 21 ? info.loadLabel(context.getPackageManager()) : info.label;
            } catch (Exception e) {
                l = info.provider.getShortClassName();
            }
            if (l == null) l = info.provider.getShortClassName();
            labels.put(key, l);
        }
        return l;
    }

    /** Runs work on the picker's own threads, which end with {@link #shutdown}. */
    void execute(Runnable work) {
        if (loader.isShutdown()) return;
        loader.execute(work);
    }

    public void shutdown() {
        loader.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }

    private interface Source {
        Drawable load();
    }

    /** Shows the cached image for key, or loads it off the UI thread scaled down to the size it is shown at. */
    private void showImage(ImageView view, String key, int widthDp, int heightDp, Source source) {
        view.setTag(key);
        Bitmap cached = images.get(key);
        view.setImageBitmap(cached);
        if (cached != null) return;
        float d = context.getResources().getDisplayMetrics().density;
        execute(() -> {
            // The list asks for the same row several times while measuring.
            Bitmap loaded = images.get(key);
            if (loaded == null) loaded = render(source, Math.round(widthDp * d), Math.round(heightDp * d));
            if (loaded == null || loader.isShutdown()) return;
            images.put(key, loaded);
            Bitmap result = loaded;
            main.post(() -> {
                if (key.equals(view.getTag())) view.setImageBitmap(result);
            });
        });
    }

    private Bitmap render(Source source, int maxW, int maxH) {
        Bitmap b = null;
        try {
            b = fit(source.load(), maxW, maxH);
        } catch (Exception | OutOfMemoryError ignored) {
            // Another app's image can be broken or enormous.
        }
        return b != null ? b
                : fit(com.piko.launcher.util.Compat.drawable(context.getResources(), R.drawable.ic_placeholder_app), maxW, maxH);
    }

    private static Bitmap fit(Drawable d, int maxW, int maxH) {
        if (d == null) return null;
        int w = d.getIntrinsicWidth(), h = d.getIntrinsicHeight();
        if (w <= 0 || h <= 0) {
            w = maxW;
            h = maxH;
        }
        float scale = Math.min(maxW / (float) w, maxH / (float) h);
        Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, b.getWidth(), b.getHeight());
        d.draw(new Canvas(b));
        return b;
    }

    public void submit(List<WidgetProviderGroup> newGroups) {
        this.groups = newGroups;
        notifyDataSetChanged();
    }

    @Override
    public int getGroupCount() {
        return groups.size();
    }

    @Override
    public int getChildrenCount(int groupPosition) {
        return groups.get(groupPosition).widgets.size();
    }

    @Override
    public WidgetProviderGroup getGroup(int groupPosition) {
        return groups.get(groupPosition);
    }

    @Override
    public AppWidgetProviderInfo getChild(int groupPosition, int childPosition) {
        return groups.get(groupPosition).widgets.get(childPosition);
    }

    @Override
    public long getGroupId(int groupPosition) {
        return groupPosition;
    }

    @Override
    public long getChildId(int groupPosition, int childPosition) {
        return groupPosition * 10000L + childPosition;
    }

    @Override
    public boolean hasStableIds() {
        return false;
    }

    @Override
    public View getGroupView(int groupPosition, boolean isExpanded, View convertView, ViewGroup parent) {
        View view = convertView;
        if (view == null) {
            view = LayoutInflater.from(context).inflate(R.layout.item_widget_group, parent, false);
        }
        WidgetProviderGroup group = groups.get(groupPosition);
        showImage(view.findViewById(R.id.app_icon), "app:" + group.packageName, 28, 28, () -> {
            if (group.appIcon != null) return group.appIcon;
            try {
                return context.getPackageManager().getApplicationIcon(group.packageName);
            } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                return null;
            }
        });
        ((TextView) view.findViewById(R.id.app_label)).setText(group.appLabel);
        int count = group.widgets.size();
        ((TextView) view.findViewById(R.id.widget_count)).setText(String.valueOf(count));
        return view;
    }

    @Override
    public View getChildView(int groupPosition, int childPosition, boolean isLastChild, View convertView, ViewGroup parent) {
        View view = convertView;
        if (view == null) {
            view = LayoutInflater.from(context).inflate(R.layout.item_widget_child, parent, false);
        }
        AppWidgetProviderInfo info = groups.get(groupPosition).widgets.get(childPosition);
        ImageView preview = view.findViewById(R.id.preview);
        TextView label = view.findViewById(R.id.widget_label);
        TextView size = view.findViewById(R.id.widget_size);

        label.setText(label(info));
        // The framework has already converted the declared dp to pixels.
        float d = context.getResources().getDisplayMetrics().density;
        size.setText(Math.round(info.minWidth / d) + "×" + Math.round(info.minHeight / d) + " dp");
        showImage(preview, info.provider.flattenToString(), 84, 64, () -> loadPreview(info));
        return view;
    }

    private Drawable loadPreview(AppWidgetProviderInfo info) {
        Drawable preview = null;
        try {
            preview = android.os.Build.VERSION.SDK_INT >= 21 ? info.loadPreviewImage(context, 0)
                    : (info.previewImage == 0 ? null
                    : context.getPackageManager().getDrawable(info.provider.getPackageName(), info.previewImage, null));
        } catch (Exception | OutOfMemoryError ignored) {
        }
        if (preview == null) {
            try {
                preview = android.os.Build.VERSION.SDK_INT >= 21 ? info.loadIcon(context, 0)
                        : (info.icon == 0 ? null
                        : context.getPackageManager().getDrawable(info.provider.getPackageName(), info.icon, null));
            } catch (Exception | OutOfMemoryError ignored) {
            }
        }
        return preview;
    }

    @Override
    public boolean isChildSelectable(int groupPosition, int childPosition) {
        return true;
    }
}
