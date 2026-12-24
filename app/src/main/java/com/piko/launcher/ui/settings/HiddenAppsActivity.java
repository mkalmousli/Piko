package com.piko.launcher.ui.settings;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.piko.launcher.R;
import com.piko.launcher.core.AppCustomizationStore;
import com.piko.launcher.core.AppIndexer;
import com.piko.launcher.core.AppInfo;
import com.piko.launcher.core.Prefs;
import com.piko.launcher.util.Compat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Tick an app to hide it from search and the "add app" pickers; a filter box narrows the list as you type. */
public final class HiddenAppsActivity extends Activity implements AppIndexer.Listener {

    private List<AppInfo> apps = new ArrayList<>();
    private final List<AppInfo> shown = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private Set<String> hidden;
    private TextView summary;
    private EditText filter;
    private Prefs prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Prefs.get(this);
        hidden = prefs.hiddenApps();
        SettingsUi ui = new SettingsUi(this, "Hidden apps");
        ui.hint("Checked apps won't appear in search results. They still launch from the home screen.");

        filter = new EditText(this);
        filter.setHint("Filter apps");
        filter.setSingleLine(true);
        filter.setTextColor(getResources().getColor(R.color.piko_text_primary));
        filter.setHintTextColor(getResources().getColor(R.color.piko_text_secondary));
        ui.root.addView(filter);

        summary = ui.text("", 12, R.color.piko_accent);
        summary.setPadding(0, ui.dp(8), 0, ui.dp(4));
        ui.root.addView(summary);

        // A recycling list: one row view per app would take seconds to build on phones with many apps.
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setCacheColorHint(0);
        list.setAdapter(adapter);
        ui.fixed();
        ui.root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        filter.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                applyFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        // Fires now if the index is ready, otherwise as soon as it is.
        AppIndexer.get(this).addListener(this);
    }

    @Override
    protected void onDestroy() {
        AppIndexer.get(this).removeListener(this);
        super.onDestroy();
    }

    @Override
    public void onIndexReady(List<AppInfo> raw) {
        apps = AppCustomizationStore.get(this).applyAll(raw);
        applyFilter();
        updateSummary();
    }

    private void applyFilter() {
        String q = com.piko.launcher.core.SearchEngine.fold(filter.getText().toString().trim());
        shown.clear();
        for (AppInfo app : apps) {
            if (Compat.isEmpty(q) || com.piko.launcher.core.SearchEngine.fold(app.label).contains(q)) shown.add(app);
        }
        adapter.notifyDataSetChanged();
    }

    private void updateSummary() {
        int n = 0;
        for (AppInfo app : apps) if (hidden.contains(app.key())) n++;
        summary.setText(n + " hidden");
    }

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            CheckBox cb = (CheckBox) convertView;
            if (cb == null) {
                cb = new CheckBox(HiddenAppsActivity.this);
                cb.setTextColor(getResources().getColor(R.color.piko_text_primary));
            }
            String key = shown.get(position).key();
            cb.setOnCheckedChangeListener(null);
            cb.setText(shown.get(position).label);
            cb.setChecked(hidden.contains(key));
            cb.setOnCheckedChangeListener((b, checked) -> {
                if (checked) hidden.add(key); else hidden.remove(key);
                prefs.setAppHidden(key, checked);
                updateSummary();
            });
            return cb;
        }
    }
}
