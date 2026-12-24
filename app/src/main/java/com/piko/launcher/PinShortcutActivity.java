package com.piko.launcher;

import android.app.Activity;
import android.content.pm.LauncherApps;
import android.content.pm.ShortcutInfo;
import android.os.Bundle;
import android.widget.Toast;

import com.piko.launcher.core.HomeItem;
import com.piko.launcher.core.HomeLayoutStore;
import com.piko.launcher.core.Prefs;

import java.util.List;

/** Handles "add to home screen" requests other apps send through ShortcutManager.requestPinShortcut. */
public final class PinShortcutActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            handle();
        } catch (Exception e) {
            Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    private void handle() {
        if (android.os.Build.VERSION.SDK_INT < 26) return;
        LauncherApps apps = (LauncherApps) getSystemService(LAUNCHER_APPS_SERVICE);
        LauncherApps.PinItemRequest request = apps == null ? null : apps.getPinItemRequest(getIntent());
        if (request == null || request.getRequestType() != LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT
                || !request.isValid()) return;
        ShortcutInfo info = request.getShortcutInfo();
        if (info == null) return;

        Prefs prefs = Prefs.get(this);
        HomeLayoutStore store = HomeLayoutStore.get(this);
        List<HomeItem> items = store.loadAll();
        HomeItem item = new HomeItem();
        item.type = HomeItem.TYPE_SHORTCUT;
        item.kind = "pin";
        item.data = info.getPackage() + "\n" + info.getId();
        CharSequence label = info.getShortLabel();
        item.label = label == null || label.length() == 0 ? info.getPackage()
                : label.length() > 100 ? label.subSequence(0, 100).toString() : label.toString();
        boolean present = false;
        for (HomeItem it : items) {
            if (it.type == HomeItem.TYPE_SHORTCUT && "pin".equals(it.kind) && item.data.equals(it.data)) present = true;
        }
        if ((!present && !assignFreeCell(prefs, items, item)) || !request.accept()) {
            Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        if (!present) {
            items.add(item);
            store.saveAll(items);
            prefs.bumpLayoutRevision();
        }
        Toast.makeText(this, item.label + " added", Toast.LENGTH_SHORT).show();
    }

    /** Puts item in the first free cell, starting at the default page; false when every page is full. */
    static boolean assignFreeCell(Prefs prefs, List<HomeItem> items, HomeItem item) {
        int cols = prefs.columns(), rows = prefs.rows(), pages = Math.max(1, prefs.gridPageCount());
        int first = Math.max(0, Math.min(prefs.defaultPage(), pages - 1));
        for (int n = 0; n < pages; n++) {
            int p = (first + n) % pages;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (!cellFree(items, p, c, r)) continue;
                    item.page = p;
                    item.col = c;
                    item.row = r;
                    return true;
                }
            }
        }
        return false;
    }

    static boolean cellFree(List<HomeItem> items, int page, int col, int row) {
        for (HomeItem it : items) {
            if (it.page != page) continue;
            if (col >= it.col && col < it.col + it.colSpan && row >= it.row && row < it.row + it.rowSpan) return false;
        }
        return true;
    }
}
