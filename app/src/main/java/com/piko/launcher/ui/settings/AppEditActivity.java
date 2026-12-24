package com.piko.launcher.ui.settings;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.piko.launcher.R;
import com.piko.launcher.core.AppCustomizationStore;
import com.piko.launcher.core.AppInfo;
import com.piko.launcher.core.IconCache;
import com.piko.launcher.core.Prefs;
import com.piko.launcher.util.Images;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/** Rename an app, add extra search tags, or swap its icon for a custom image. */
public final class AppEditActivity extends Activity {

    private static final String EXTRA_PKG = "pkg";
    private static final String EXTRA_ACT = "act";
    private static final String EXTRA_LABEL = "label";
    private static final int REQ_PICK_ICON = 4201;

    public static void start(Context context, AppInfo app) {
        Intent intent = new Intent(context, AppEditActivity.class);
        intent.putExtra(EXTRA_PKG, app.packageName);
        intent.putExtra(EXTRA_ACT, app.activityName);
        intent.putExtra(EXTRA_LABEL, app.label);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    private AppCustomizationStore store;
    private String pkg, act, key, rawLabel;
    private String pendingIconPath, savedIconPath;
    /** Icon files created on this screen; all but the one that gets saved are deleted again. */
    private java.util.ArrayList<String> created = new java.util.ArrayList<>();
    private android.app.AlertDialog iconDialog;
    private ImageView iconPreview;
    private EditText nameInput, tagsInput;
    private android.widget.CompoundButton hideLabelSwitch;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = AppCustomizationStore.get(this);
        pkg = getIntent().getStringExtra(EXTRA_PKG);
        act = getIntent().getStringExtra(EXTRA_ACT);
        rawLabel = getIntent().getStringExtra(EXTRA_LABEL);
        key = pkg + "/" + act;

        AppCustomizationStore.Entry existing = store.get(key);
        savedIconPath = existing != null ? existing.iconPath : null;
        pendingIconPath = savedIconPath;
        if (savedInstanceState != null) {
            pendingIconPath = savedInstanceState.getString("icon");
            java.util.ArrayList<String> files = savedInstanceState.getStringArrayList("created");
            if (files != null) created = files;
        }

        setContentView(buildView(existing));
        if (savedInstanceState != null) {
            nameInput.setText(savedInstanceState.getString("name"));
            tagsInput.setText(savedInstanceState.getString("tags"));
            hideLabelSwitch.setChecked(savedInstanceState.getBoolean("hide"));
        }
        SettingsUi.installAppBar(this, getString(R.string.menu_edit_app));
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("icon", pendingIconPath);
        out.putStringArrayList("created", created);
        out.putString("name", nameInput.getText().toString());
        out.putString("tags", tagsInput.getText().toString());
        out.putBoolean("hide", hideLabelSwitch.isChecked());
    }

    @Override
    protected void onDestroy() {
        if (iconDialog != null) iconDialog.dismiss();
        if (isFinishing()) {
            AppCustomizationStore.Entry now = store.get(key);
            String used = now == null ? null : now.iconPath;
            if (savedIconPath != null) created.add(savedIconPath);
            File dir = new File(getFilesDir(), "custom_icons");
            for (String path : created) {
                if (!path.equals(used) && dir.equals(new File(path).getParentFile())) new File(path).delete();
            }
        }
        super.onDestroy();
    }

    private View buildView(AppCustomizationStore.Entry existing) {
        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        iconPreview = new ImageView(this);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(72), dp(72));
        iconParams.gravity = Gravity.CENTER_HORIZONTAL;
        iconParams.bottomMargin = dp(12);
        iconPreview.setLayoutParams(iconParams);
        String iconLabel = existing != null && existing.label != null ? existing.label : rawLabel;
        IconCache.get(this).load(new AppInfo(pkg, act, iconLabel, "", pendingIconPath), iconPreview, dp(72));
        root.addView(iconPreview);

        Button changeIconBtn = new Button(this);
        changeIconBtn.setText(R.string.change_icon);
        changeIconBtn.setOnClickListener(v -> pickIcon());
        root.addView(changeIconBtn);

        TextView nameLabel = new TextView(this);
        nameLabel.setText(R.string.app_name_label);
        nameLabel.setPadding(0, dp(16), 0, dp(4));
        root.addView(nameLabel);

        nameInput = new EditText(this);
        nameInput.setText(existing != null && existing.label != null ? existing.label : rawLabel);
        root.addView(nameInput);

        TextView tagsLabel = new TextView(this);
        tagsLabel.setText(R.string.app_tags_label);
        tagsLabel.setPadding(0, dp(16), 0, dp(4));
        root.addView(tagsLabel);

        tagsInput = new EditText(this);
        tagsInput.setHint(R.string.app_tags_hint);
        if (existing != null) tagsInput.setText(existing.tags);
        root.addView(tagsInput);

        hideLabelSwitch = com.piko.launcher.util.Compat.newSwitch(this);
        hideLabelSwitch.setText(R.string.hide_name_on_home);
        hideLabelSwitch.setTextColor(getResources().getColor(R.color.piko_text_primary));
        hideLabelSwitch.setPadding(0, dp(16), 0, 0);
        hideLabelSwitch.setChecked(existing != null && existing.hideLabel);
        root.addView(hideLabelSwitch);

        LinearLayout buttonRow = new LinearLayout(this);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);
        buttonRow.setPadding(0, dp(24), 0, 0);

        Button resetBtn = new Button(this);
        resetBtn.setText(R.string.action_reset);
        resetBtn.setOnClickListener(v -> {
            store.clear(key);
            IconCache.get(this).evict(null);
            Prefs.get(this).bumpLayoutRevision();
            Toast.makeText(this, R.string.action_reset, Toast.LENGTH_SHORT).show();
            finish();
        });
        buttonRow.addView(resetBtn);

        Button saveBtn = new Button(this);
        saveBtn.setText(R.string.action_save);
        saveBtn.setOnClickListener(v -> save());
        buttonRow.addView(saveBtn);

        root.addView(buttonRow);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        return scroll;
    }

    private void pickIcon() {
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.change_icon)
                .setItems(new String[]{"Icons from your apps", "Icon pack", "Image from device"}, (d, which) -> {
                    if (which == 0) pickFromApps();
                    else if (which == 1) pickFromPack();
                    else pickImage();
                })
                .show();
    }

    private void pickImage() {
        Intent intent = new Intent(android.os.Build.VERSION.SDK_INT >= 19
                ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        try {
            startActivityForResult(intent, REQ_PICK_ICON);
        } catch (Exception e) {
            Toast.makeText(this, R.string.no_handler, Toast.LENGTH_SHORT).show();
        }
    }

    private void pickFromApps() {
        // The index already holds every label, sorted; only the icons still have to be loaded.
        java.util.List<AppInfo> apps = com.piko.launcher.core.AppIndexer.get(this).snapshot();
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (AppInfo app : apps) labels.add(app.label);
        android.content.pm.PackageManager pm = getPackageManager();
        showIconGrid(labels, i -> pm.getActivityIcon(
                new android.content.ComponentName(apps.get(i).packageName, apps.get(i).activityName)));
    }

    private void pickFromPack() {
        com.piko.launcher.core.IconPacks packs = com.piko.launcher.core.IconPacks.get(this);
        // Parses the pack's whole icon list the first time.
        new Thread(() -> {
            java.util.List<String> names = packs.drawableNames();
            runOnUiThread(() -> {
                if (isFinishing()) return;
                if (com.piko.launcher.util.Compat.isEmpty(names)) {
                    Toast.makeText(this, "Choose an icon pack in Settings first", Toast.LENGTH_LONG).show();
                    return;
                }
                showIconGrid(names, i -> packs.drawableByName(names.get(i)));
            });
        }).start();
    }

    private interface DrawableAt {
        android.graphics.drawable.Drawable get(int index) throws Exception;
    }

    /** Searchable grid of icons; tapping one renders it to a PNG and uses it as this app's icon. */
    private void showIconGrid(java.util.List<String> labels, DrawableAt source) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(12), dp(12), 0);
        EditText filter = new EditText(this);
        filter.setHint(R.string.search_hint);
        filter.setSingleLine(true);
        box.addView(filter);
        android.widget.GridView grid = new android.widget.GridView(this);
        grid.setNumColumns(5);
        grid.setVerticalSpacing(dp(8));
        box.addView(grid, new LinearLayout.LayoutParams(-1, dp(360)));

        final java.util.List<Integer> shown = new java.util.ArrayList<>();
        final AppEditActivity self = this;
        final android.os.Handler main = new android.os.Handler();
        final java.util.concurrent.ExecutorService loader = java.util.concurrent.Executors.newFixedThreadPool(2);
        final com.piko.launcher.util.LruCache<Integer, android.graphics.drawable.Drawable> loaded =
                new com.piko.launcher.util.LruCache<>(80);
        android.widget.BaseAdapter adapter = new android.widget.BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public Object getItem(int p) { return shown.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int p, View v, android.view.ViewGroup parent) {
                ImageView iv = v instanceof ImageView ? (ImageView) v : new ImageView(self);
                iv.setLayoutParams(new android.widget.AbsListView.LayoutParams(dp(48), dp(48)));
                iv.setPadding(dp(4), dp(4), dp(4), dp(4));
                Integer index = shown.get(p);
                iv.setTag(index);
                android.graphics.drawable.Drawable ready = loaded.get(index);
                iv.setImageDrawable(ready);
                if (ready == null && !loader.isShutdown()) loader.execute(() -> {
                    if (!index.equals(iv.getTag())) return; // scrolled away in the meantime
                    android.graphics.drawable.Drawable d = load(source, index);
                    if (d == null) return;
                    loaded.put(index, d);
                    main.post(() -> {
                        if (index.equals(iv.getTag())) iv.setImageDrawable(d);
                    });
                });
                return iv;
            }
        };
        Runnable refresh = () -> {
            String q = filter.getText().toString().trim().toLowerCase(java.util.Locale.ENGLISH);
            shown.clear();
            for (int i = 0; i < labels.size(); i++) {
                if (com.piko.launcher.util.Compat.isEmpty(q) || labels.get(i).toLowerCase(java.util.Locale.ENGLISH).contains(q)) shown.add(i);
            }
            adapter.notifyDataSetChanged();
        };
        refresh.run();
        grid.setAdapter(adapter);
        filter.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) { refresh.run(); }
            @Override public void afterTextChanged(android.text.Editable e) { }
        });
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this).setView(box).create();
        grid.setOnItemClickListener((parent, view, position, id) -> {
            android.graphics.drawable.Drawable d = load(source, shown.get(position));
            if (d != null) applyPickedDrawable(d);
            dialog.dismiss();
        });
        dialog.setOnDismissListener(d -> loader.shutdownNow());
        iconDialog = dialog;
        dialog.show();
    }

    private static android.graphics.drawable.Drawable load(DrawableAt source, int index) {
        try {
            return source.get(index);
        } catch (Exception | OutOfMemoryError e) {
            return null; // uninstalled meanwhile, or a broken icon
        }
    }

    private void applyPickedDrawable(android.graphics.drawable.Drawable d) {
        int size = dp(96);
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bmp);
        d.setBounds(0, 0, size, size);
        d.draw(canvas);
        useIcon(saveBitmap(bmp));
    }

    private void useIcon(String path) {
        if (path == null) {
            Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        pendingIconPath = path;
        created.add(path);
        IconCache.get(this).load(new AppInfo(pkg, act, nameInput.getText().toString(), "", pendingIconPath), iconPreview, dp(72));
    }

    private String saveBitmap(Bitmap bitmap) {
        try {
            File dir = new File(getFilesDir(), "custom_icons");
            if (!dir.exists()) dir.mkdirs();
            // A fresh name per pick so the icon cache can't serve the previous image.
            File outFile = new File(dir, key.replace("/", "_") + "_" + System.currentTimeMillis() + ".png");
            try (OutputStream out = new FileOutputStream(outFile)) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
            return outFile.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_ICON || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        new Thread(() -> {
            String path = copyIconToInternalStorage(uri);
            runOnUiThread(() -> {
                if (!isFinishing()) useIcon(path);
                else if (path != null) new File(path).delete();
            });
        }).start();
    }

    private String copyIconToInternalStorage(Uri source) {
        // Icons are drawn far smaller than a photo; storing it whole would make every load decode it whole.
        int max = dp(192);
        Bitmap bitmap = Images.decode(getContentResolver(), source, max, max);
        if (bitmap == null) return null;
        try {
            float scale = max / (float) Math.max(bitmap.getWidth(), bitmap.getHeight());
            if (scale < 1f) {
                bitmap = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                        Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
            }
            return saveBitmap(bitmap);
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    private void save() {
        String name = nameInput.getText().toString().trim();
        String tags = tagsInput.getText().toString().trim();
        store.save(key, com.piko.launcher.util.Compat.isEmpty(name) ? null : name, tags, pendingIconPath, hideLabelSwitch.isChecked());
        Prefs.get(this).bumpLayoutRevision();
        IconCache.get(this).evict(null);
        finish();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }
}
