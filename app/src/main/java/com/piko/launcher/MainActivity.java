package com.piko.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import com.piko.launcher.util.Popup;
import android.widget.TextView;
import android.widget.Toast;

import com.piko.launcher.core.AppIndexer;
import com.piko.launcher.core.AppInfo;
import com.piko.launcher.core.ContactIndexer;
import com.piko.launcher.core.ContactInfo;
import com.piko.launcher.core.HomeItem;
import com.piko.launcher.core.IconCache;
import com.piko.launcher.core.HomeLayoutStore;
import com.piko.launcher.core.Prefs;
import com.piko.launcher.core.SearchEngine;
import com.piko.launcher.core.SearchLearningStore;
import com.piko.launcher.core.SearchResult;
import com.piko.launcher.core.UsageStore;
import com.piko.launcher.ui.AppListAdapter;
import com.piko.launcher.ui.HorizontalPager;
import com.piko.launcher.ui.SearchResultAdapter;
import com.piko.launcher.ui.home.HomeGridLayout;
import com.piko.launcher.ui.home.HomeIconViewFactory;
import com.piko.launcher.ui.settings.SettingsActivity;
import com.piko.launcher.ui.widget.WidgetHostController;
import com.piko.launcher.ui.widget.WidgetPickerActivity;
import com.piko.launcher.util.IntentUtil;
import com.piko.launcher.util.PermissionUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Piko's home screen: a search-first page (index 0, focused with the
 * keyboard up by default) followed by N configurable icon/widget grid pages,
 * all swipeable through {@link HorizontalPager}.
 */
public final class MainActivity extends Activity implements AppIndexer.Listener, ContactIndexer.Listener {
    private static final java.util.regex.Pattern EMAIL = java.util.regex.Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");

    private static final int REQ_PICK_WIDGET_PROVIDER = 771;
    private static final int REQ_PICK_SHORTCUT_ICON = 772;
    private static final int REQ_BIND_WIDGET = 774;
    private static final int REQ_CONFIGURE_WIDGET = 773;

    private Prefs prefs;
    private UsageStore usageStore;
    private HomeLayoutStore layoutStore;
    private SearchEngine searchEngine;
    private WidgetHostController widgetHostController;

    private HorizontalPager pager;
    private FrameLayout pagerRoot;
    private LinearLayout overviewBar, overviewTop;
    private TextView overviewTitle;
    private LinearLayout ovRow;
    private View ovTidy, ovDefault, ovDelete, ovWidget, ovAddPage, ovAddLeft, ovPrev, ovNext;
    private boolean overview;
    private LinearLayout pageIndicator;
    private EditText searchInput;
    private View resultsOverlay;
    private ListView resultsList;
    private TextView emptyText;
    private FrameLayout idleWidgetArea;
    private SearchResultAdapter searchAdapter;

    private final List<HomeGridLayout> gridPages = new ArrayList<>();
    private List<HomeItem> homeItems = new ArrayList<>();
    private List<AppInfo> rawApps = new ArrayList<>();
    private List<AppInfo> currentApps = new ArrayList<>();
    private List<ContactInfo> currentContacts = new ArrayList<>();
    private List<SearchResult> currentResults = new ArrayList<>();

    private int pendingWidgetPage, pendingWidgetCol, pendingWidgetRow, pendingWidgetId = -1;
    private String pendingDirectCallNumber;
    private int builtLayoutRevision;
    private boolean destroyed;
    private final List<AlertDialog> dialogs = new ArrayList<>();
    /** Pages whose items are not inflated yet: only the visible one is built before the first frame. */
    private final List<HomeGridLayout> unpopulated = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Prefs.get(this);
        usageStore = UsageStore.get(this);
        layoutStore = HomeLayoutStore.get(this);
        searchEngine = new SearchEngine(usageStore, SearchLearningStore.get(this));
        widgetHostController = WidgetHostController.get(this);

        setContentView(R.layout.activity_main);
        com.piko.launcher.core.Background.apply(this, findViewById(R.id.root), Prefs.get(this));
        builtLayoutRevision = prefs.layoutRevision();
        buildPages();
        if (savedInstanceState != null) restorePending(savedInstanceState);

        AppIndexer.get(this).addListener(this);
        ContactIndexer.get(this).addListener(this);
        ensureContactsSearchable();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        AppIndexer.get(this).removeListener(this);
        ContactIndexer.get(this).removeListener(this);
        closeDialogs(false);
        Popup.dismissLast();
        super.onDestroy();
    }

    /** What a pending widget, icon or call request needs if the process dies while the other screen is open. */
    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("widgetId", pendingWidgetId);
        out.putInt("widgetPage", pendingWidgetPage);
        out.putInt("widgetCol", pendingWidgetCol);
        out.putInt("widgetRow", pendingWidgetRow);
        out.putBoolean("widgetChoose", pendingWidgetChoose);
        out.putInt("editingShortcut", editingShortcut == null ? -1 : homeItems.indexOf(editingShortcut));
        out.putString("callNumber", pendingDirectCallNumber);
    }

    private void restorePending(Bundle in) {
        pendingWidgetId = in.getInt("widgetId", -1);
        pendingWidgetPage = in.getInt("widgetPage", 0);
        pendingWidgetCol = in.getInt("widgetCol", 0);
        pendingWidgetRow = in.getInt("widgetRow", 0);
        pendingWidgetChoose = in.getBoolean("widgetChoose", false);
        int edited = in.getInt("editingShortcut", -1);
        if (edited >= 0 && edited < homeItems.size() && homeItems.get(edited).type == HomeItem.TYPE_SHORTCUT) {
            editingShortcut = homeItems.get(edited);
        }
        pendingDirectCallNumber = in.getString("callNumber");
    }

    /** Remembers an open dialog so Home and onDestroy can close it. */
    private void track(AlertDialog dialog) {
        for (int i = dialogs.size() - 1; i >= 0; i--) if (!dialogs.get(i).isShowing()) dialogs.remove(i);
        dialogs.add(dialog);
    }

    private void closeDialogs(boolean cancel) {
        List<AlertDialog> open = new ArrayList<>(dialogs);
        dialogs.clear();
        for (AlertDialog d : open) {
            if (!d.isShowing()) continue;
            if (cancel) d.cancel();
            else d.dismiss();
        }
    }

    /** Contacts show up in search automatically once permission is granted; ask exactly once. */
    private void ensureContactsSearchable() {
        if (PermissionUtil.has(this, android.Manifest.permission.READ_CONTACTS)) {
            // The index outlives this activity and follows contact changes itself; don't requery on every recreate.
            if (com.piko.launcher.util.Compat.isEmpty(ContactIndexer.get(this).snapshot())) ContactIndexer.get(this).loadAsync();
        } else if (prefs.isFirstRunDone() && !prefs.contactsPermissionAsked()) {
            // Not during first-run setup: finishing it recreates this activity and would swallow the question.
            prefs.setContactsPermissionAsked(true);
            track(new AlertDialog.Builder(this)
                    .setTitle("Search your contacts?")
                    .setMessage("Piko can show contacts in search and let you call or message them. Contacts stay on your device. You can change this later in Settings › Permissions.")
                    .setPositiveButton("Allow", (d, w) -> PermissionUtil.requestContacts(this))
                    .setNegativeButton("Not now", null)
                    .show());
        }
    }

    // ---------------------------------------------------------------- pages

    private void buildPages() {
        pagerRoot = findViewById(R.id.pager_root);
        pageIndicator = findViewById(R.id.page_indicator);

        pager = new HorizontalPager(this);
        pagerRoot.addView(pager, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        homeItems = layoutStore.loadAll();

        buildSearchPage();

        int pageCount = Math.max(1, prefs.gridPageCount());
        for (int i = 0; i < pageCount; i++) {
            HomeGridLayout grid = createGrid(i, prefs.columns(), prefs.rows());
            gridPages.add(grid);
            pager.addView(grid);
        }
        int home = defaultIndex();
        for (int i = 0; i < pageCount; i++) {
            if (i == home) populateGridPage(gridPages.get(i), i);
            else unpopulated.add(gridPages.get(i));
        }
        // Set before the first layout, so the first frame already shows the default page.
        pager.setCurrentItem(home, false);

        buildPageIndicator(pageCount);
        updatePageIndicator(pager.getCurrentItem());
        pager.setOnPageChangeListener(index -> {
            updatePageIndicator(index);
            updateOverviewTitle();
        });
        rootView = findViewById(R.id.root);
        bottomGroup = findViewById(R.id.bottom_group);
        rootView.getViewTreeObserver().addOnGlobalLayoutListener(this::syncKeyboardLayout);
        if (unpopulated.size() > 0) {
            pager.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    pager.getViewTreeObserver().removeOnPreDrawListener(this);
                    pager.post(MainActivity.this::populateNextPage);
                    return true;
                }
            });
        }

        if (!prefs.isFirstRunDone()) startActivity(new Intent(this, com.piko.launcher.ui.settings.SetupActivity.class));
    }

    /** One page per message, so typing right after start stays responsive. */
    private void populateNextPage() {
        if (destroyed || unpopulated.size() == 0) return;
        HomeGridLayout grid = unpopulated.remove(0);
        populateGridPage(grid, gridPages.indexOf(grid));
        if (unpopulated.size() > 0) pager.post(this::populateNextPage);
    }

    /** Anything that looks at or edits the children of a page needs all of them to be there. */
    private void finishPopulating() {
        while (unpopulated.size() > 0) {
            HomeGridLayout grid = unpopulated.remove(0);
            populateGridPage(grid, gridPages.indexOf(grid));
        }
    }

    private View buildSearchPage() {
        View page = LayoutInflater.from(this).inflate(R.layout.page_search, null, false);
        searchInput = page.findViewById(R.id.search_input);
        resultsList = page.findViewById(R.id.results_list);
        emptyText = page.findViewById(R.id.empty_text);
        idleWidgetArea = page.findViewById(R.id.idle_widget_area);
        ImageButton settingsButton = page.findViewById(R.id.btn_settings);

        // The search bar is shared by every page, so it lives outside the pager.
        View searchBar = page.findViewById(R.id.search_bar);
        ((ViewGroup) searchBar.getParent()).removeView(searchBar);
        ((ViewGroup) findViewById(R.id.search_bar_container)).addView(searchBar);

        // Results are an overlay above the pager, shown only while typing; page 0 is a normal grid page.
        resultsOverlay = page.findViewById(R.id.results_overlay);
        resultsOverlay.setOnClickListener(v -> focusSearch());
        ((ViewGroup) resultsOverlay.getParent()).removeView(resultsOverlay);
        resultsOverlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams overlayLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        ((FrameLayout) findViewById(R.id.root)).addView(resultsOverlay, 1, overlayLp);


        searchAdapter = new SearchResultAdapter(this, new SearchResultAdapter.Listener() {
            @Override
            public void onCall(String phoneNumber) {
                doCall(phoneNumber);
            }

            @Override
            public void onContactActed(ContactInfo contact) {
                searchEngine.recordChoice(searchInput.getText().toString(), SearchEngine.contactKey(contact));
            }

            @Override
            public void onWebSearch(String query, String engineId) {
                IntentUtil.webSearch(MainActivity.this, engineId, query);
            }
        });
        resultsList.setAdapter(searchAdapter);

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // Keyboards re-commit unchanged text while composing.
                String query = s.toString();
                if (!query.equals(lastQuery)) filterAndShow(query);
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        if (android.os.Build.VERSION.SDK_INT >= 3) searchInput.setOnEditorActionListener((v, actionId, event) -> {
            boolean isEnter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == EditorInfo.IME_ACTION_SEARCH || isEnter) {
                activateBestResult();
                return true;
            }
            return false;
        });

        resultsList.setOnItemClickListener((AdapterView<?> parent, View v, int position, long id) -> {
            SearchResult result = searchAdapter.getResultAt(position);
            if (result.type == SearchResult.TYPE_APP) {
                launchApp(result.app);
            } else if (result.type == SearchResult.TYPE_ACTION) {
                result.action.run();
            } else if (result.type == SearchResult.TYPE_WEB) {
                IntentUtil.webSearch(this, primaryEngine(), result.text);
            } else if (result.type == SearchResult.TYPE_CALC && result.value != null) {
                copyCalc(result);
            }
        });

        // The results overlay is not inside the pager, so only vertical drift matters, but still
        // veto the long-press if the finger moved so scrolling the list never opens a menu.
        final float[] listDown = new float[2];
        final boolean[] listMoved = new boolean[1];
        final int listSlop = Math.max(4, com.piko.launcher.util.Compat.touchSlop(this) / 2);
        resultsList.setOnTouchListener((v, ev) -> {
            if (com.piko.launcher.util.Compat.actionMasked(ev) == android.view.MotionEvent.ACTION_DOWN) {
                listDown[0] = ev.getX();
                listDown[1] = ev.getY();
                listMoved[0] = false;
            } else if (com.piko.launcher.util.Compat.actionMasked(ev) == android.view.MotionEvent.ACTION_MOVE
                    && (Math.abs(ev.getX() - listDown[0]) > listSlop || Math.abs(ev.getY() - listDown[1]) > listSlop)) {
                listMoved[0] = true;
            }
            return false;
        });
        resultsList.setOnItemLongClickListener((AdapterView<?> parent, View v, int position, long id) -> {
            if (listMoved[0]) return true;
            SearchResult result = searchAdapter.getResultAt(position);
            if (result.type == SearchResult.TYPE_APP) {
                showAppOptionsMenu(v, result.app);
                return true;
            }
            if (result.type == SearchResult.TYPE_ACTION && result.copyText != null) {
                IntentUtil.copyToClipboard(this, "copy", result.copyText);
                return true;
            }
            if (result.type == SearchResult.TYPE_ACTION && result.shortcutKind != null) {
                Popup menu = new Popup(this, v);
                menu.getMenu().add(0, 1, 0, R.string.menu_add_to_home);
                menu.setOnMenuItemClickListener(m -> {
                    HomeItem item = new HomeItem();
                    item.type = HomeItem.TYPE_SHORTCUT;
                    item.kind = result.shortcutKind;
                    item.data = result.shortcutData;
                    item.label = result.chipLabel != null ? result.chipLabel : result.text;
                    placeOnHome(item);
                    return true;
                });
                menu.show();
                return true;
            }
            return false;
        });

        searchInput.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
            int n = searchAdapter.getCount();
            if (n == 0) return false;
            int sel = searchAdapter.getSelected() < 0 ? n - 1 : searchAdapter.getSelected();
            if (code == android.view.KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
            else if (code == android.view.KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(n - 1, sel + 1);
            else return false;
            searchAdapter.setSelected(sel);
            if (android.os.Build.VERSION.SDK_INT >= 8) resultsList.smoothScrollToPosition(sel);
            else resultsList.setSelection(sel);
            return true;
        });

        settingsButton.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));

        return page;
    }

    /** Enter/search-action activates the top-ranked match — the one rendered nearest the search bar. */
    private void activateBestResult() {
        String query = searchInput.getText().toString();
        if (!query.equals(lastQuery)) filterAndShow(query);
        if (com.piko.launcher.util.Compat.isEmpty(currentResults)) return;
        int sel = searchAdapter.getSelected();
        SearchResult best = sel >= 0 && sel < searchAdapter.getCount() ? searchAdapter.getResultAt(sel) : currentResults.get(0);
        if (best.type == SearchResult.TYPE_APP) {
            launchApp(best.app);
        } else if (best.type == SearchResult.TYPE_ACTION) {
            best.action.run();
        } else if (best.type == SearchResult.TYPE_CONTACT) {
            doCall(best.contact.phoneNumber);
            searchEngine.recordChoice(searchInput.getText().toString(), SearchEngine.contactKey(best.contact));
        } else if (best.type == SearchResult.TYPE_WEB) {
            IntentUtil.webSearch(this, primaryEngine(), best.text);
        }
        else if (best.type == SearchResult.TYPE_CALC && best.value != null) copyCalc(best);
        // Nothing but the web engines matched: use the first one (unless the apps simply aren't loaded yet).
        else if (best.type == SearchResult.TYPE_CHIPS && best.groupKey == null && AppIndexer.get(this).isLoaded()) best.chips.get(0).run.run();
    }

    private void copyCalc(SearchResult r) {
        IntentUtil.copyToClipboard(this, r.text, r.value);
        if (r.text != null && !com.piko.launcher.util.Compat.isEmpty(r.text)) prefs.addCalcHistory(r.text, r.value);
    }

    /** The first enabled engine, used when the user taps the web-search row itself rather than an engine chip. */
    private String primaryEngine() {
        List<String> enabled = prefs.enabledSearchEngines();
        return com.piko.launcher.util.Compat.isEmpty(enabled) ? "google" : enabled.get(0);
    }

    private HomeGridLayout createGrid(int pageId, int columns, int rows) {
        HomeGridLayout grid = new HomeGridLayout(this, columns, rows);
        grid.setFreeform(prefs.freeform());
        grid.setLongPressEnabled(!overview);
        grid.setCallbacks(new HomeGridLayout.Callbacks() {
            @Override
            public void onEmptyTap() {
                if (!overview) focusSearch();
            }

            @Override
            public void onEmptyCellLongPress(int col, int row) {
                if (overview) showAddItemMenu(grid, pageId, col, row);
                else enterOverview();
            }

            @Override
            public int[] actionsFor(View child) {
                HomeItem item = (HomeItem) child.getTag();
                if (item.type == HomeItem.TYPE_APP) {
                    return new int[]{HomeGridLayout.ACTION_REMOVE, HomeGridLayout.ACTION_UNINSTALL, HomeGridLayout.ACTION_INFO,
                            HomeGridLayout.ACTION_EDIT, HomeGridLayout.ACTION_NAME};
                }
                if (item.type == HomeItem.TYPE_SHORTCUT || item.type == HomeItem.TYPE_FOLDER) {
                    return new int[]{HomeGridLayout.ACTION_REMOVE, HomeGridLayout.ACTION_EDIT};
                }
                return item.type == HomeItem.TYPE_WIDGET
                        ? new int[]{HomeGridLayout.ACTION_REMOVE, HomeGridLayout.ACTION_RESIZE}
                        : new int[]{HomeGridLayout.ACTION_REMOVE};
            }

            @Override
            public void onItemAction(View child, int action) {
                HomeItem item = (HomeItem) child.getTag();
                switch (action) {
                    case HomeGridLayout.ACTION_REMOVE:
                        removeHomeItem(grid, item, child);
                        break;
                    case HomeGridLayout.ACTION_UNINSTALL:
                        IntentUtil.uninstall(MainActivity.this, item.packageName);
                        break;
                    case HomeGridLayout.ACTION_INFO:
                        IntentUtil.openAppInfo(MainActivity.this, item.packageName);
                        break;
                    case HomeGridLayout.ACTION_EDIT:
                        if (item.type == HomeItem.TYPE_SHORTCUT) editShortcut(grid, item, child);
                        else if (item.type == HomeItem.TYPE_FOLDER) renameItem(item, child);
                        else com.piko.launcher.ui.settings.AppEditActivity.start(MainActivity.this, toAppInfo(item));
                        break;
                    case HomeGridLayout.ACTION_RESIZE:
                        resizeWidget(grid, item, child);
                        break;
                    case HomeGridLayout.ACTION_NAME:
                        toggleLabel(child, item);
                        break;
                }
            }

            @Override
            public void onItemMoved(View child, int newCol, int newRow) {
                HomeItem item = (HomeItem) child.getTag();
                item.col = newCol;
                item.row = newRow;
                HomeGridLayout.GridLayoutParams lp = (HomeGridLayout.GridLayoutParams) child.getLayoutParams();
                item.fx = lp.fx;
                item.fy = lp.fy;
                layoutStore.saveAll(homeItems);
            }

            @Override
            public void onItemRemoveRequested(View child) {
                HomeItem item = (HomeItem) child.getTag();
                removeHomeItem(grid, item, child);
            }

            @Override
            public HomeGridLayout onItemDragToPage(View child, int direction) {
                return moveItemToAdjacentPage(grid, child, direction);
            }

            @Override
            public void onItemResized(View child) {
                HomeItem item = (HomeItem) child.getTag();
                HomeGridLayout.GridLayoutParams lp = (HomeGridLayout.GridLayoutParams) child.getLayoutParams();
                item.colSpan = lp.colSpan;
                item.rowSpan = lp.rowSpan;
                item.col = lp.col;
                item.row = lp.row;
                item.fx = lp.fx;
                item.fy = lp.fy;
                item.fw = lp.fw;
                item.fh = lp.fh;
                if (android.os.Build.VERSION.SDK_INT >= 16 && child instanceof android.appwidget.AppWidgetHostView) {
                    float d = getResources().getDisplayMetrics().density;
                    int w = Math.round(child.getWidth() / d), h = Math.round(child.getHeight() / d);
                    ((android.appwidget.AppWidgetHostView) child).updateAppWidgetSize(null, w, h, w, h);
                }
                layoutStore.saveAll(homeItems);
            }

            @Override
            public void onItemLongPress(View child) {
                showHomeItemMenu(grid, child);
            }
        });
        return grid;
    }

    private HomeGridLayout.GridLayoutParams paramsFor(HomeGridLayout grid, HomeItem item) {
        HomeGridLayout.GridLayoutParams lp = grid.gridParams(item.col, item.row, item.colSpan, item.rowSpan);
        lp.fx = item.fx;
        lp.fy = item.fy;
        lp.fw = item.fw;
        lp.fh = item.fh;
        return lp;
    }

    private void toggleLabel(View child, HomeItem item) {
        com.piko.launcher.core.AppCustomizationStore store = com.piko.launcher.core.AppCustomizationStore.get(this);
        String key = item.packageName + "/" + item.activityName;
        boolean hide = !store.hidesLabel(key);
        store.setHideLabel(key, hide);
        View label = child.findViewById(R.id.label);
        if (label != null) label.setVisibility(hide || prefs.hideAllLabels() ? View.GONE : View.VISIBLE);
    }

    @android.annotation.TargetApi(16)
    private void populateGridPage(HomeGridLayout grid, int pageIndex) {
        for (HomeItem item : homeItems) {
            if (item.page != pageIndex) continue;
            if (item.type != HomeItem.TYPE_WIDGET) {
                grid.addView(viewForItem(item), paramsFor(grid, item));
            } else {
                AppWidgetProviderInfo info = widgetHostController.infoFor(item.appWidgetId);
                if (info == null) continue;
                AppWidgetHostView hostView;
                try {
                    hostView = widgetHostController.createView(this, item.appWidgetId, info);
                } catch (Exception e) {
                    continue;
                }
                hostView.setTag(item);
                grid.addView(hostView, paramsFor(grid, item));
            }
        }
    }

    private View rootView, bottomGroup;
    private int syncedHeight = -1, syncedBottom = -1;
    private int maxRootHeight;
    private boolean keyboardUp;

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        maxRootHeight = 0;
        syncedHeight = -1;
        if (searchAdapter != null) searchAdapter.setShowSelection(keyboardUp || hasHardwareKeyboard());
    }

    private boolean hasHardwareKeyboard() {
        android.content.res.Configuration c = getResources().getConfiguration();
        return c.keyboard != android.content.res.Configuration.KEYBOARD_NOKEYS
                && (android.os.Build.VERSION.SDK_INT < 3 || c.hardKeyboardHidden == android.content.res.Configuration.HARDKEYBOARDHIDDEN_NO);
    }

    /**
     * The window still resizes for the keyboard, but the page area keeps its full size and the results overlay
     * stops above the bottom group, so nothing on the pages is squeezed or re-laid out.
     */
    private void syncKeyboardLayout() {
        View root = rootView;
        View bottom = bottomGroup;
        int h = root.getHeight();
        // Runs after every layout pass of the window, and everything below depends on these two heights.
        if (h <= 0 || (h == syncedHeight && bottom.getHeight() == syncedBottom)) return;
        maxRootHeight = Math.max(maxRootHeight, h);
        int full = maxRootHeight;
        android.view.WindowInsets wi = android.os.Build.VERSION.SDK_INT >= 23 ? root.getRootWindowInsets() : null;
        if (wi != null && android.os.Build.VERSION.SDK_INT >= 21) {
            android.graphics.Point real = new android.graphics.Point();
            getWindowManager().getDefaultDisplay().getRealSize(real);
            int[] loc = new int[2];
            root.getLocationOnScreen(loc);
            full = Math.max(full, real.y - loc[1] - wi.getStableInsetBottom());
        }
        if (wi != null || android.os.Build.VERSION.SDK_INT < 23) {
            syncedHeight = h;
            syncedBottom = bottom.getHeight();
        }
        ViewGroup.LayoutParams plp = pagerRoot.getLayoutParams();
        if (plp.height != full) {
            plp.height = full;
            pagerRoot.setLayoutParams(plp);
        }
        FrameLayout.LayoutParams olp = (FrameLayout.LayoutParams) resultsOverlay.getLayoutParams();
        if (olp.bottomMargin != bottom.getHeight()) {
            olp.bottomMargin = bottom.getHeight();
            resultsOverlay.setLayoutParams(olp);
        }
        boolean up = h < full - dp(120);
        if (up != keyboardUp) {
            keyboardUp = up;
            searchAdapter.setShowSelection(up || hasHardwareKeyboard());
            if (!up && !hasHardwareKeyboard() && searchInput.hasFocus()) searchInput.clearFocus();
        }
    }

    private void buildPageIndicator(int totalPages) {
        pageIndicator.removeAllViews();
        pageIndicator.setVisibility(resultsOverlay.getVisibility() == View.VISIBLE ? View.GONE : totalPages > 1 ? View.VISIBLE : View.INVISIBLE);
        float d = getResources().getDisplayMetrics().density;
        int dotSize = (int) (7 * d);
        int margin = (int) (4 * d);
        int home = defaultIndex();
        for (int i = 0; i < totalPages; i++) {
            View dot;
            LinearLayout.LayoutParams lp;
            if (i == home) {
                android.widget.ImageView h = new android.widget.ImageView(this);
                h.setImageResource(R.drawable.ic_home);
                dot = h;
                lp = new LinearLayout.LayoutParams((int) (14 * d), (int) (14 * d));
            } else {
                dot = new View(this);
                dot.setBackgroundResource(R.drawable.bg_dot_indicator);
                lp = new LinearLayout.LayoutParams(dotSize, dotSize);
            }
            lp.setMargins(margin, 0, margin, 0);
            dot.setLayoutParams(lp);
            pageIndicator.addView(dot);
        }
    }

    private void updatePageIndicator(int index) {
        int home = defaultIndex();
        for (int i = 0; i < pageIndicator.getChildCount(); i++) {
            View c = pageIndicator.getChildAt(i);
            if ((i == home) != (c instanceof android.widget.ImageView)) {
                buildPageIndicator(pageIndicator.getChildCount());
                updatePageIndicator(index);
                return;
            }
            if (c instanceof android.widget.ImageView) {
                com.piko.launcher.util.Compat.tint((android.widget.ImageView) c, i == index ? 0xFF7C9CFF : 0xFF6B7080);
            } else {
                c.setBackgroundResource(i == index ? R.drawable.bg_dot_indicator_active : R.drawable.bg_dot_indicator);
            }
        }
    }

    // -------------------------------------------------------------- search

    private String lastQuery = "";

    /** Apps or contacts changed: only matters while a query is on screen. */
    private void refreshSearch() {
        String query = searchInput.getText().toString();
        if (!com.piko.launcher.util.Compat.isEmpty(query)) filterAndShow(query);
    }

    /** The engines shown as chips; reading them parses JSON, so they are kept until the next resume. */
    private List<com.piko.launcher.core.WebSearchEngines.Engine> webEngines;

    private List<com.piko.launcher.core.WebSearchEngines.Engine> webEngines() {
        if (webEngines == null) {
            webEngines = new ArrayList<>();
            for (String id : prefs.enabledSearchEngines()) webEngines.add(prefs.engineById(id));
        }
        return webEngines;
    }

    private String conversionQuery, conversionValue;
    private boolean conversionFailed;

    /** The currency row for this query; the rate is looked up once however often the list is rebuilt. */
    private SearchResult conversionRow(String query) {
        if (!query.equals(conversionQuery)) {
            conversionQuery = query;
            conversionValue = null;
            conversionFailed = false;
            com.piko.launcher.core.CurrencyConverter.convertAsync(query, new com.piko.launcher.core.CurrencyConverter.Callback() {
                @Override
                public void onResult(String forQuery, double convertedValue, String toCurrency) {
                    if (destroyed || !forQuery.equals(conversionQuery)) return;
                    conversionValue = com.piko.launcher.core.MathEval.format(convertedValue) + " " + toCurrency;
                    for (SearchResult r : currentResults) {
                        if (r.type == SearchResult.TYPE_CALC && r.value == null && forQuery.equals(r.text)) r.value = conversionValue;
                    }
                    searchAdapter.notifyDataSetChanged();
                }

                @Override
                public void onFailure(String forQuery) {
                    if (destroyed || !forQuery.equals(conversionQuery)) return;
                    conversionFailed = true;
                    refreshSearch();
                }
            });
        }
        if (!conversionFailed) return SearchResult.forCalc(query, conversionValue);
        return SearchResult.forAction(null, query, "No exchange rate available. Tap to retry.", () -> {
            conversionQuery = null;
            refreshSearch();
        }).withIcon(R.drawable.ic_calc);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** An optional +, a digit, then only digits, spaces and - ( ) . with at least three digits in total. */
    private static boolean looksLikePhoneNumber(String s) {
        int digits = 0;
        int start = s.startsWith("+") ? 1 : 0;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (isDigit(c)) digits++;
            else if (i == start || " \t-().".indexOf(c) < 0) return false;
        }
        return digits >= 3;
    }

    private void filterAndShow(String query) {
        if (!query.equals(lastQuery)) expandedContacts.clear();
        lastQuery = query;
        boolean idle = com.piko.launcher.util.Compat.isEmpty(query);
        if (idle) {
            conversionQuery = null;
            currentResults = new ArrayList<>();
            renderResults(true);
            return;
        }
        if (overview) exitOverview();
        currentResults = searchEngine.searchAll(
                prefs.flag(Prefs.FLAG_SEARCH_APPS) ? currentApps : new ArrayList<>(),
                prefs.flag(Prefs.FLAG_SEARCH_CONTACTS) ? currentContacts : new ArrayList<>(), query);

        String trimmed = query.trim();
        if (prefs.flag(Prefs.FLAG_SEARCH_CURRENCY) && com.piko.launcher.core.CurrencyConverter.looksLikeConversion(trimmed)) {
            currentResults.add(0, conversionRow(trimmed));
        } else if (prefs.flag(Prefs.FLAG_SEARCH_CALC) && com.piko.launcher.core.MathEval.looksLikeExpression(trimmed)) {
            Double value = com.piko.launcher.core.MathEval.evaluate(trimmed);
            if (value != null) {
                currentResults.add(0, SearchResult.forCalc(trimmed, com.piko.launcher.core.MathEval.format(value)));
            }
        }
        if (trimmed.equalsIgnoreCase("history") || trimmed.equalsIgnoreCase("calc history")) {
            List<String[]> hist = prefs.calcHistory();
            int at = 0;
            for (String[] h : hist) currentResults.add(at++, SearchResult.forCalc(h[0], h[1]));
            if (!com.piko.launcher.util.Compat.isEmpty(hist)) {
                currentResults.add(at, SearchResult.forAction(null, "Clear calculation history", "Piko", () -> {
                    prefs.clearCalcHistory();
                    searchInput.setText("");
                }).withIcon(R.drawable.ic_trash));
            } else {
                currentResults.add(at, SearchResult.forAction(null, "No calculations yet", "Tap a result to save it", () -> { })
                        .withIcon(R.drawable.ic_calc));
            }
        }
        if (prefs.flag(Prefs.FLAG_SEARCH_CONTACTS) && looksLikePhoneNumber(trimmed)
                && !hasContactWithNumber(trimmed)) {
            // Not in the address book: still offer call/message for the typed number.
            int at = !com.piko.launcher.util.Compat.isEmpty(currentResults) && currentResults.get(0).type == SearchResult.TYPE_CALC ? 1 : 0;
            currentResults.add(at, SearchResult.forContact(new ContactInfo(-1, trimmed, trimmed)));
        }
        if (trimmed.indexOf('.') > 0 && URL_PATTERN.matcher(trimmed).matches()) {
            int at = !com.piko.launcher.util.Compat.isEmpty(currentResults) && currentResults.get(0).type == SearchResult.TYPE_CALC ? 1 : 0;
            String lower = trimmed.toLowerCase(java.util.Locale.ENGLISH);
            int scheme = lower.startsWith("https://") ? 8 : lower.startsWith("http://") ? 7 : 0;
            final String url = scheme > 0 ? trimmed : "https://" + trimmed;
            String host = trimmed.substring(scheme);
            if (host.startsWith("www.")) host = host.substring(4);
            if (host.indexOf('/') >= 0) host = host.substring(0, host.indexOf('/'));
            currentResults.add(at, SearchResult.forAction(null, "Open " + trimmed, "Website", () -> openUrl(url))
                    .withIcon(HomeIconViewFactory.iconForKind("url")).pinnable("url", url).chipLabel(host));
        }
        if (prefs.flag(Prefs.FLAG_SEARCH_CONTACTS) && trimmed.indexOf('@') > 0 && EMAIL.matcher(trimmed).matches()) {
            int at = !com.piko.launcher.util.Compat.isEmpty(currentResults) && currentResults.get(0).type == SearchResult.TYPE_CALC ? 1 : 0;
            currentResults.addAll(at, emailRows(trimmed));
        }
        if (prefs.flag(Prefs.FLAG_SEARCH_WEB)) {
            List<SearchResult.Chip> chips = new ArrayList<>();
            for (com.piko.launcher.core.WebSearchEngines.Engine e : webEngines()) {
                final String engineId = e.id;
                SearchResult.Chip c = new SearchResult.Chip();
                c.badge = com.piko.launcher.util.Compat.isEmpty(e.label) ? "?" : e.label.substring(0, 1);
                c.label = e.label;
                c.color = chipColor("web");
                c.run = () -> IntentUtil.webSearch(this, engineId, trimmed);
                c.onLongPress = v -> {
                    SearchResult pin = SearchResult.forAction(null, e.label + " · " + trimmed,
                            trimmed, null).pinnable("web", engineId + "\n" + trimmed);
                    showAddToHome(v, pin);
                };
                chips.add(c);
            }
            // A handful of engines fit in one strip; more wrap onto extra strips.
            for (int i = 0; i < chips.size(); i += 5) {
                currentResults.add(SearchResult.forChips(new ArrayList<>(chips.subList(i, Math.min(chips.size(), i + 5)))));
            }
        }
        currentResults = explodeContacts(currentResults, query);
        if (prefs.flag(Prefs.FLAG_QUICK_ACTIONS)) addQuickActions(trimmed);

        renderResults(false);
    }

    private static int chipColor(String kind) {
        switch (kind == null ? "" : kind) {
            case "call": return 0xFF2E9F64;
            case "sms": return 0xFF4A7BE0;
            case "wa": return 0xFF1FA855;
            case "wacall": return 0xFF138A7A;
            case "contact": return 0xFF6B7690;
            case "copy": case "copyemail": return 0xFFC98A1E;
            case "email": return 0xFFD2574B;
            case "addcontact": case "addemail": return 0xFF8A5CD6;
            case "web": return 0xFF5B6FD6;
            default: return 0xFF6B7690;
        }
    }

    private static String chipText(SearchResult k) {
        if (k.chipLabel != null) return k.chipLabel;
        switch (k.shortcutKind == null ? "" : k.shortcutKind) {
            case "call": return "Call";
            case "sms": return "SMS";
            case "wa": return "WhatsApp";
            case "wacall": return "WA call";
            case "contact": return "Open";
            case "addcontact": case "addemail": return "Add";
            case "copy": case "copyemail": return "Copy";
            case "email": return "Write";
            default: return k.text;
        }
    }

    private interface Kids {
        List<SearchResult> build();
    }

    /**
     * A header row that toggles a strip of compact action buttons shown right after it.
     * The buttons are built when the strip is first shown (see {@link #renderResults}): a short query matches many
     * contacts, and most of them are never opened.
     * {@code fixed}: nothing to collapse (a lone result), so the buttons are always shown and the header is a plain label.
     */
    private List<SearchResult> group(String key, String title, String sub, int icon, String copy, Kids kids, boolean fixed) {
        List<SearchResult> rows = new ArrayList<>();
        SearchResult header = SearchResult.forAction(null, title, sub, () -> {
            if (fixed) return;
            if (!expandedContacts.remove(key)) expandedContacts.add(key);
            renderResults(false); // groups are resolved at render time, so toggling needs no new search
        }).withIcon(icon).copyOnLongPress(copy);
        header.groupKey = key;
        header.groupFixed = fixed;
        rows.add(header);
        SearchResult strip = SearchResult.forChips(null);
        strip.action = () -> {
            strip.chips = new ArrayList<>();
            for (SearchResult k : kids.build()) {
                SearchResult.Chip c = new SearchResult.Chip();
                c.icon = k.icon;
                c.badge = k.badge;
                c.label = chipText(k);
                c.color = chipColor(k.shortcutKind);
                c.run = k.action;
                if (k.shortcutKind != null) c.onLongPress = v -> showAddToHome(v, k);
                strip.chips.add(c);
            }
        };
        strip.groupKey = key;
        strip.groupFixed = fixed;
        rows.add(strip);
        return rows;
    }

    private void showAddToHome(View anchor, SearchResult result) {
        Popup menu = new Popup(this, anchor);
        menu.getMenu().add(0, 1, 0, R.string.menu_add_to_home);
        menu.setOnMenuItemClickListener(m -> {
            HomeItem item = new HomeItem();
            item.type = HomeItem.TYPE_SHORTCUT;
            item.kind = result.shortcutKind;
            item.data = result.shortcutData;
            item.label = result.chipLabel != null ? result.chipLabel : result.text;
            placeOnHome(item);
            return true;
        });
        menu.show();
    }

    private final java.util.Set<String> expandedContacts = new java.util.HashSet<>();

    /** Shows each contact as one row; tapping it expands one row per enabled action (call, SMS, WhatsApp...), keeping ranking order. */
    private List<SearchResult> explodeContacts(List<SearchResult> in, String query) {
        List<SearchResult> out = new ArrayList<>();
        int contactCount = 0;
        for (SearchResult r : in) if (r.type == SearchResult.TYPE_CONTACT) contactCount++;
        for (SearchResult r : in) {
            if (r.type != SearchResult.TYPE_CONTACT) {
                out.add(r);
                continue;
            }
            final ContactInfo c = r.contact;
            final String who = c.name.equals(c.phoneNumber) ? c.phoneNumber : c.name;
            final String sub = c.name.equals(c.phoneNumber) ? "" : c.phoneNumber;
            out.addAll(group("c:" + SearchEngine.contactKey(c), who, sub, R.drawable.ic_person, c.phoneNumber,
                    () -> contactActions(c, who, sub, query), contactCount == 1));
        }
        return out;
    }

    private List<SearchResult> contactActions(ContactInfo c, String who, String sub, String q) {
        List<SearchResult> out = new ArrayList<>();
        if (prefs.flag(Prefs.FLAG_ACTION_CALL)) out.add(contactAction("call", c.phoneNumber, getString(R.string.act_call, who), sub, c, q,
                () -> doCall(c.phoneNumber)));
        if (prefs.flag(Prefs.FLAG_ACTION_SMS)) out.add(contactAction("sms", c.phoneNumber, getString(R.string.act_sms, who), sub, c, q,
                () -> IntentUtil.sendSms(this, c.phoneNumber)));
        if (prefs.flag(Prefs.FLAG_ACTION_WA_MESSAGE)) out.add(contactAction("wa", c.phoneNumber, getString(R.string.act_wa_message, who), sub, c, q,
                () -> IntentUtil.whatsAppMessage(this, c.phoneNumber)));
        if (prefs.flag(Prefs.FLAG_ACTION_WA_CALL)) out.add(contactAction("wacall", c.phoneNumber, getString(R.string.act_wa_call, who), sub, c, q,
                () -> IntentUtil.whatsAppCall(this, c.phoneNumber, false)));
        if (c.contactId >= 0) out.add(contactAction("contact", String.valueOf(c.contactId), getString(R.string.act_open_contact, who), sub, c, q,
                () -> IntentUtil.openContactInfo(this, c.contactId)));
        else out.add(contactAction("addcontact", c.phoneNumber, getString(R.string.act_add_contact), c.phoneNumber, c, q,
                () -> addToContacts(c.phoneNumber)));
        out.add(contactAction("copy", c.phoneNumber, getString(R.string.act_copy_number, who), sub, c, q,
                () -> IntentUtil.copyToClipboard(this, "number", c.phoneNumber)));
        return out;
    }

    private List<SearchResult> emailRows(String email) {
        List<SearchResult> kids = new ArrayList<>();
        kids.add(SearchResult.forAction(null, getString(R.string.act_write_email, email), "", () -> writeEmail(email))
                .withIcon(HomeIconViewFactory.iconForKind("email")).pinnable("email", email));
        kids.add(SearchResult.forAction(null, getString(R.string.act_add_contact), email, () -> addEmailToContacts(email))
                .withIcon(HomeIconViewFactory.iconForKind("addemail")).pinnable("addemail", email));
        kids.add(SearchResult.forAction(null, getString(R.string.act_copy_email), email,
                () -> IntentUtil.copyToClipboard(this, "email", email))
                .withIcon(HomeIconViewFactory.iconForKind("copyemail")).pinnable("copyemail", email));
        return group("e:" + email, email, "", R.drawable.ic_mail, email, () -> kids, true);
    }

    private static final java.util.regex.Pattern URL_PATTERN = java.util.regex.Pattern.compile(
            "(?i)^(https?://)?([a-z0-9-]+\\.)+[a-z]{2,}(:\\d+)?(/\\S*)?$");

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void writeEmail(String email) {
        try {
            startActivity(new Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:" + email)));
        } catch (Exception e) {
            Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void addEmailToContacts(String email) {
        Intent intent = new Intent(android.provider.ContactsContract.Intents.Insert.ACTION);
        intent.setType(android.provider.ContactsContract.RawContacts.CONTENT_TYPE);
        intent.putExtra(android.provider.ContactsContract.Intents.Insert.EMAIL, email);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void addToContacts(String number) {
        Intent intent = new Intent(android.provider.ContactsContract.Intents.Insert.ACTION);
        intent.setType(android.provider.ContactsContract.RawContacts.CONTENT_TYPE);
        intent.putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, number);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private SearchResult contactAction(String kind, String data, String title, String sub, ContactInfo c, String query, Runnable run) {
        return SearchResult.forAction(null, title, sub, () -> {
            run.run();
            if (c.contactId >= 0) searchEngine.recordChoice(query, SearchEngine.contactKey(c));
        }).withIcon(HomeIconViewFactory.iconForKind(kind)).pinnable(kind, data);
    }

    // ---------------------------------------------------- piko quick actions

    private static final String[][] PIKO_ACTIONS = {
            {"history", "Calculation history", "calc calculator math history recent results"},
            {"settings", "Piko settings", "settings preferences options config"},
            {"overview", "Edit home screen", "edit pages overview rearrange zoom organize"},
            {"addpage", "Add page", "new page add"},
            {"setdefault", "Make this page the default", "default home page start"},
            {"hidenames", "Show or hide app names", "hide show names labels toggle"},
            {"freeform", "Free-form or grid placement", "freeform grid snap placement toggle"},
            {"iconpack", "Icon pack", "icon pack theme"},
            {"hidden", "Hidden apps", "hidden apps hide"},
            {"permissions", "Permissions", "permissions contacts access"},
            {"setup", "Run setup again", "setup welcome first run"},
    };

    private static final String[] PIKO_KEYWORDS = new String[PIKO_ACTIONS.length];

    static {
        for (int i = 0; i < PIKO_ACTIONS.length; i++) {
            PIKO_KEYWORDS[i] = " " + PIKO_ACTIONS[i][1].toLowerCase(java.util.Locale.ENGLISH) + " " + PIKO_ACTIONS[i][2];
        }
    }

    private static final java.util.regex.Pattern SPACES = java.util.regex.Pattern.compile("\\s+");

    private void addQuickActions(String query) {
        String q = query.toLowerCase(java.util.Locale.ENGLISH);
        if (q.length() < 2) return;
        String[] tokens = SPACES.split(q);
        int at = 0;
        for (int i = 0; i < currentResults.size(); i++) {
            if (currentResults.get(i).type == SearchResult.TYPE_APP) at = i + 1;
        }
        for (int i = 0; i < PIKO_ACTIONS.length; i++) {
            String[] a = PIKO_ACTIONS[i];
            String hay = PIKO_KEYWORDS[i];
            boolean all = true;
            for (String t : tokens) if (!hay.contains(" " + t)) all = false;
            if (!all) continue;
            final String id = a[0];
            currentResults.add(at++, SearchResult.forAction(null, a[1], "Piko", () -> runPikoAction(id))
                    .withIcon(R.drawable.ic_bolt).pinnable("piko", id));
        }
    }

    private void runPikoAction(String id) {
        if (id.equals("history")) {
            searchInput.setText("history");
            searchInput.setSelection(searchInput.getText().length());
            return;
        }
        searchInput.setText("");
        hideKeyboard();
        switch (id) {
            case "settings": startActivity(new Intent(this, SettingsActivity.class)); break;
            case "overview": enterOverview(); break;
            case "addpage": addPage(gridPages.size()); break;
            case "setdefault":
                prefs.setDefaultPage(pager.getCurrentItem());
                updatePageIndicator(pager.getCurrentItem());
                Toast.makeText(this, R.string.ov_default_set, Toast.LENGTH_SHORT).show();
                break;
            case "hidenames":
                prefs.setHideAllLabels(!prefs.hideAllLabels());
                prefs.bumpLayoutRevision();
                com.piko.launcher.util.Compat.recreate(this);
                break;
            case "freeform":
                prefs.setFreeform(!prefs.freeform());
                prefs.bumpLayoutRevision();
                com.piko.launcher.util.Compat.recreate(this);
                break;
            case "iconpack": startActivity(new Intent(this, com.piko.launcher.ui.settings.IconPackActivity.class)); break;
            case "hidden": startActivity(new Intent(this, com.piko.launcher.ui.settings.HiddenAppsActivity.class)); break;
            case "permissions": startActivity(new Intent(this, com.piko.launcher.ui.settings.PermissionsActivity.class)); break;
            case "setup": startActivity(new Intent(this, com.piko.launcher.ui.settings.SetupActivity.class)); break;
        }
    }

    /** Executes a pinned shortcut from the home screen. */
    private void runShortcut(String kind, String data) {
        switch (kind) {
            case "call": doCall(data); break;
            case "sms": IntentUtil.sendSms(this, data); break;
            case "wa": IntentUtil.whatsAppMessage(this, data); break;
            case "wacall": IntentUtil.whatsAppCall(this, data, false); break;
            case "contact":
                try {
                    IntentUtil.openContactInfo(this, Long.parseLong(data));
                } catch (NumberFormatException ignored) {
                }
                break;
            case "copy": IntentUtil.copyToClipboard(this, "number", data); break;
            case "addcontact": addToContacts(data); break;
            case "email": writeEmail(data); break;
            case "addemail": addEmailToContacts(data); break;
            case "copyemail": IntentUtil.copyToClipboard(this, "email", data); break;
            case "web": {
                int nl = data.indexOf('\n');
                IntentUtil.webSearch(this, nl < 0 ? data : data.substring(0, nl), nl < 0 ? "" : data.substring(nl + 1));
                break;
            }
            case "url": openUrl(data); break;
            case "intent": {
                try {
                    Intent i = com.piko.launcher.util.Compat.parseUri(data.substring(data.indexOf('\n') + 1));
                    // Checked again here: the shortcut may have been saved by an older version, which did not check.
                    i = InstallShortcutReceiver.safeTarget(this, i);
                    if (i == null) throw new SecurityException();
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception e) {
                    Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
                }
                break;
            }
            case "pin": {
                int nl = data.indexOf('\n');
                try {
                    if (android.os.Build.VERSION.SDK_INT < 25) throw new IllegalStateException();
                    ((android.content.pm.LauncherApps) getSystemService(Context.LAUNCHER_APPS_SERVICE)).startShortcut(
                            data.substring(0, nl), data.substring(nl + 1), null, null, android.os.Process.myUserHandle());
                } catch (Exception e) {
                    Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
                }
                break;
            }
            case "piko": runPikoAction(data); break;
        }
    }

    private boolean hasContactWithNumber(String typed) {
        String digits = SearchEngine.digits(typed);
        for (SearchResult r : currentResults) {
            if (r.type == SearchResult.TYPE_CONTACT
                    && SearchEngine.digits(r.contact.phoneNumber).endsWith(digits)) return true;
        }
        return false;
    }

    private void renderResults(boolean idle) {
        // Best match renders nearest the search bar: reverse so it lands last in a stackFromBottom list.
        List<SearchResult> display = new ArrayList<>();
        for (SearchResult r : currentResults) {
            if (r.groupKey != null) {
                boolean open = r.groupFixed || expandedContacts.contains(r.groupKey);
                if (r.type == SearchResult.TYPE_CHIPS) {
                    if (!open) continue;
                    if (r.chips == null) r.action.run();
                } else {
                    r.group = r.groupFixed ? SearchResult.GROUP_FIXED : open ? SearchResult.GROUP_OPEN : SearchResult.GROUP_HEADER;
                }
            }
            display.add(r);
        }
        Collections.reverse(display);
        searchAdapter.submit(display, searchInput.getText().toString());
        if (!idle && !com.piko.launcher.util.Compat.isEmpty(display)) searchAdapter.setSelected(display.size() - 1);

        boolean hasResults = !com.piko.launcher.util.Compat.isEmpty(display);
        resultsOverlay.setVisibility(idle ? View.GONE : View.VISIBLE);
        pageIndicator.setVisibility(!idle ? View.GONE : gridPages.size() > 1 ? View.VISIBLE : View.INVISIBLE);
        resultsList.setVisibility(hasResults ? View.VISIBLE : View.GONE);
        emptyText.setVisibility(!hasResults ? View.VISIBLE : View.GONE);
    }

    private void launchApp(AppInfo app) {
        IntentUtil.launchApp(this, app);
        usageStore.recordLaunch(app.key());
        searchEngine.recordChoice(searchInput.getText().toString(), app.key());
        searchInput.setText("");
        hideKeyboard();
    }

    private void showAppOptionsMenu(View anchor, AppInfo app) {
        Popup menu = new Popup(this, anchor);
        menu.getMenu().add(0, 1, 0, R.string.menu_add_to_home);
        menu.getMenu().add(0, 2, 1, R.string.menu_app_info);
        menu.getMenu().add(0, 3, 2, R.string.menu_edit_app);
        menu.getMenu().add(0, 4, 3, R.string.menu_uninstall);
        if (android.os.Build.VERSION.SDK_INT >= 26 && !android.appwidget.AppWidgetManager.getInstance(this)
                .getInstalledProvidersForPackage(app.packageName, null).isEmpty()) {
            menu.getMenu().add(0, 5, 1, R.string.menu_app_widgets);
        }
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 5:
                    startWidgetPicker(pager.getCurrentItem(), 0, 0, app.packageName);
                    return true;
                case 1:
                    addAppToFirstFreeCell(app);
                    return true;
                case 2:
                    IntentUtil.openAppInfo(this, app.packageName);
                    return true;
                case 3:
                    com.piko.launcher.ui.settings.AppEditActivity.start(this, app);
                    return true;
                case 4:
                    IntentUtil.uninstall(this, app.packageName);
                    return true;
            }
            return false;
        });
        menu.show();
    }

    // --------------------------------------------------------- add to grid

    private HomeGridLayout gridForPage(int pageId) {
        return gridPages.get(Math.max(0, Math.min(pageId, gridPages.size() - 1)));
    }

    private void showAddItemMenu(HomeGridLayout grid, int pageIndex, int col, int row) {
        Popup menu = new Popup(this, grid);
        menu.getMenu().add(0, 1, 0, R.string.menu_add_app);
        if (WidgetHostController.SUPPORTED) menu.getMenu().add(0, 2, 1, R.string.menu_add_widget);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) {
                showAppPickerDialog(pageIndex, col, row);
            } else {
                startWidgetPicker(pageIndex, col, row, null);
            }
            return true;
        });
        menu.show();
    }

    private boolean pendingWidgetChoose;
    private int placingWidgetId = -1;
    private float pendingCenterX = -1f, pendingCenterY = -1f;

    private void cancelPlacing() {
        if (placingWidgetId < 0) return;
        widgetHostController.deleteAppWidgetId(placingWidgetId);
        placingWidgetId = -1;
    }

    /** Overview tap while a widget waits for a spot: place it centred on the tapped point. */
    private boolean placeWidgetAtTap(float rawX, float rawY) {
        HomeGridLayout grid = gridForPage(pager.getCurrentItem());
        int[] loc = new int[2];
        grid.getLocationOnScreen(loc);
        float scale = grid.getWidth() > 0 ? grid.getWidth() * com.piko.launcher.util.Compat.getScaleX(pagerRoot) : 1f;
        float fx = (rawX - loc[0]) / scale, fy = (rawY - loc[1]) / (grid.getHeight() * com.piko.launcher.util.Compat.getScaleY(pagerRoot));
        if (fx < 0 || fx > 1 || fy < 0 || fy > 1) return false;
        int id = placingWidgetId;
        placingWidgetId = -1;
        pendingWidgetPage = pager.getCurrentItem();
        pendingCenterX = fx * grid.getColumns();
        pendingCenterY = fy * grid.getRows();
        placeWidget(id);
        return true;
    }

    private void startWidgetPicker(int pageIndex, int col, int row, String onlyPackage) {
        if (!WidgetHostController.SUPPORTED) return;
        pendingWidgetPage = pageIndex;
        pendingWidgetCol = col;
        pendingWidgetRow = row;
        Intent intent = new Intent(this, WidgetPickerActivity.class);
        if (onlyPackage != null) intent.putExtra(WidgetPickerActivity.EXTRA_PACKAGE, onlyPackage);
        startActivityForResult(intent, REQ_PICK_WIDGET_PROVIDER);
    }

    private void addAppToFirstFreeCell(AppInfo app) {
        HomeItem item = new HomeItem();
        item.type = HomeItem.TYPE_APP;
        item.packageName = app.packageName;
        item.activityName = app.activityName;
        item.label = app.label;
        placeOnHome(item);
    }

    /** Puts a new item in the first free cell, preferring the page the user is looking at. */
    private boolean placeOnHome(HomeItem item) {
        int current = pager.getCurrentItem();
        for (int n = 0; n < gridPages.size(); n++) {
            int p = (current + n) % gridPages.size();
            HomeGridLayout grid = gridPages.get(p);
            int[] cell = findFreeArea(grid, 1, 1);
            if (cell == null) continue;
            item.page = p;
            item.col = cell[0];
            item.row = cell[1];
            homeItems.add(item);
            layoutStore.saveAll(homeItems);
            grid.addView(viewForItem(item), grid.gridParams(cell[0], cell[1], 1, 1));
            Toast.makeText(this, R.string.menu_add_to_home, Toast.LENGTH_SHORT).show();
            return true;
        }
        Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
        return false;
    }

    /** Builds and wires the home view for an app, shortcut or folder item. */
    private View viewForItem(HomeItem item) {
        View view;
        switch (item.type) {
            case HomeItem.TYPE_SHORTCUT:
                view = HomeIconViewFactory.createShortcut(this, item);
                view.setOnClickListener(v -> runShortcut(item.kind, item.data));
                break;
            case HomeItem.TYPE_FOLDER:
                view = HomeIconViewFactory.createFolder(this, item);
                view.setOnClickListener(v -> openFolder(item, view));
                break;
            default:
                view = HomeIconViewFactory.createAppIcon(this, item);
                view.setOnClickListener(v -> IntentUtil.launchApp(this, toAppInfo(item)));
        }
        return view;
    }

    private interface AppChooserListener {
        void onPick(AppInfo app, View anchor, AlertDialog dialog);
    }

    private void showAppPickerDialog(int pageIndex, int col, int row) {
        showAppChooser((app, v, dialog) -> {
            HomeItem item = new HomeItem();
            item.type = HomeItem.TYPE_APP;
            item.page = pageIndex;
            item.col = col;
            item.row = row;
            item.packageName = app.packageName;
            item.activityName = app.activityName;
            item.label = app.label;
            homeItems.add(item);
            layoutStore.saveAll(homeItems);

            HomeGridLayout grid = gridForPage(pageIndex);
            View view = HomeIconViewFactory.createAppIcon(this, item);
            view.setOnClickListener(v2 -> IntentUtil.launchApp(this, toAppInfo(item)));
            grid.addView(view, grid.gridParams(col, row, 1, 1));

            dialog.dismiss();
        });
    }

    private void showAppChooser(AppChooserListener listener) {
        View dialogView = LayoutInflater.from(this).inflate(R.layout.page_search, null, false);
        EditText input = dialogView.findViewById(R.id.search_input);
        ListView list = dialogView.findViewById(R.id.results_list);
        dialogView.findViewById(R.id.btn_settings).setVisibility(View.GONE);
        dialogView.findViewById(R.id.idle_widget_area).setVisibility(View.GONE);

        AppListAdapter adapter = new AppListAdapter(this);
        adapter.submit(searchEngine.search(currentApps, ""));
        list.setAdapter(adapter);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(dialogView)
                .create();

        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                adapter.submit(searchEngine.search(currentApps, s.toString()));
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        list.setOnItemClickListener((parent, v, position, id) ->
                listener.onPick(adapter.getAppAt(position), v, dialog));

        dialog.show();
        track(dialog);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // Results arrive before onResume: don't save a stale list over what was added from outside meanwhile.
        if (prefs.layoutRevision() != builtLayoutRevision) homeItems = layoutStore.loadAll();
        if (requestCode == REQ_PICK_WIDGET_PROVIDER) {
            if (resultCode != RESULT_OK || data == null) return;
            ComponentName provider = data.getParcelableExtra(WidgetPickerActivity.EXTRA_PROVIDER);
            if (provider == null) return;
            pendingWidgetChoose = data.getBooleanExtra(WidgetPickerActivity.EXTRA_CHOOSE_PLACE, false);
            startWidgetBind(provider);
        } else if (requestCode == REQ_PICK_SHORTCUT_ICON) {
            if (resultCode != RESULT_OK || data == null || data.getData() == null || editingShortcut == null) return;
            String path = saveShortcutIcon(data.getData());
            if (path == null) {
                Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
            } else if (editIconPreview == null) {
                // The process died behind the picker and took the edit dialog with it: apply the icon directly.
                editingShortcut.iconPath = path;
                layoutStore.saveAll(homeItems);
                refreshItemView(editingShortcut);
                editingShortcut = null;
            } else {
                editedIconPath = path;
                refreshEditIconPreview();
            }
        } else if (requestCode == REQ_BIND_WIDGET || requestCode == REQ_CONFIGURE_WIDGET) {
            int id = pendingWidgetId;
            if (id < 0 && data != null) id = data.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1);
            pendingWidgetId = -1;
            if (id < 0) return;
            if (resultCode != RESULT_OK) widgetHostController.deleteAppWidgetId(id);
            else if (requestCode == REQ_BIND_WIDGET) proceedAfterWidgetBind(id);
            else placeWidget(id);
        }
    }

    private void refreshItemView(HomeItem item) {
        for (HomeGridLayout grid : gridPages) {
            for (int i = 0; i < grid.getChildCount(); i++) {
                View child = grid.getChildAt(i);
                if (child.getTag() != item) continue;
                ViewGroup.LayoutParams lp = child.getLayoutParams();
                grid.removeViewAt(i);
                grid.addView(viewForItem(item), i, lp);
                return;
            }
        }
    }

    /**
     * Allocates a widget id for the provider chosen in {@link WidgetPickerActivity} and binds it.
     * Most providers bind silently via {@code bindAppWidgetIdIfAllowed}; a few require the user to
     * confirm via the system's {@code ACTION_APPWIDGET_BIND} permission screen.
     */
    @android.annotation.TargetApi(16)
    private void startWidgetBind(ComponentName provider) {
        int widgetId = widgetHostController.allocateAppWidgetId();
        if (widgetHostController.manager().bindAppWidgetIdIfAllowed(widgetId, provider)) {
            proceedAfterWidgetBind(widgetId);
        } else {
            Intent bindIntent = new Intent(AppWidgetManager.ACTION_APPWIDGET_BIND);
            bindIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
            bindIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider);
            pendingWidgetId = widgetId;
            try {
                startActivityForResult(bindIntent, REQ_BIND_WIDGET);
            } catch (Exception e) {
                pendingWidgetId = -1;
                widgetHostController.deleteAppWidgetId(widgetId);
                Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
            }
        }
    }

    @android.annotation.TargetApi(16)
    private void proceedAfterWidgetBind(int widgetId) {
        AppWidgetProviderInfo info = widgetHostController.infoFor(widgetId);
        if (info == null) {
            widgetHostController.deleteAppWidgetId(widgetId);
            return;
        }
        if (info.configure != null) {
            pendingWidgetId = widgetId;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 21) {
                    // Goes through the system, which may also open configure activities that are not exported.
                    Bundle options = android.os.Build.VERSION.SDK_INT < 34 ? null : android.app.ActivityOptions.makeBasic()
                            .setPendingIntentBackgroundActivityStartMode(
                                    android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
                    widgetHostController.host().startAppWidgetConfigureActivityForResult(this, widgetId, 0, REQ_CONFIGURE_WIDGET, options);
                } else {
                    Intent configureIntent = new Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE);
                    configureIntent.setComponent(info.configure);
                    configureIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
                    startActivityForResult(configureIntent, REQ_CONFIGURE_WIDGET);
                }
                return;
            } catch (Exception e) {
                // Declared a configure activity that can't actually be launched; fall through to defaults.
                pendingWidgetId = -1;
            }
        }
        placeWidget(widgetId);
    }

    @android.annotation.TargetApi(16)
    private void placeWidget(int widgetId) {
        AppWidgetProviderInfo info = widgetHostController.infoFor(widgetId);
        if (info == null) {
            widgetHostController.deleteAppWidgetId(widgetId);
            return;
        }
        if (pendingWidgetChoose) {
            pendingWidgetChoose = false;
            placingWidgetId = widgetId;
            enterOverview();
            Toast.makeText(this, R.string.place_hint, Toast.LENGTH_LONG).show();
            return;
        }
        HomeGridLayout grid = gridForPage(pendingWidgetPage);
        finishPopulating();
        // A result delivered after the process died arrives before the first layout, so the grid may have no size yet.
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        double cellW = Math.max(1, grid.getWidth() > 0 ? grid.getWidth() : dm.widthPixels) / (double) grid.getColumns();
        double cellH = Math.max(1, grid.getHeight() > 0 ? grid.getHeight() : dm.heightPixels) / (double) grid.getRows();
        // AppWidgetManager already converted minWidth/minHeight to px.
        int colSpan = Math.max(1, Math.min(grid.getColumns(), (int) Math.ceil(info.minWidth / cellW)));
        int rowSpan = Math.max(1, Math.min(grid.getRows(), (int) Math.ceil(info.minHeight / cellH)));

        int col = pendingWidgetCol;
        int row = pendingWidgetRow;
        if (pendingCenterX >= 0) {
            col = Math.max(0, Math.min(grid.getColumns() - colSpan, Math.round(pendingCenterX - colSpan / 2f)));
            row = Math.max(0, Math.min(grid.getRows() - rowSpan, Math.round(pendingCenterY - rowSpan / 2f)));
            pendingCenterX = pendingCenterY = -1f;
        }
        if (!grid.isAreaFree(col, row, colSpan, rowSpan, null)) {
            int[] free = findFreeArea(grid, colSpan, rowSpan);
            if (free == null) {
                Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
                widgetHostController.deleteAppWidgetId(widgetId);
                return;
            }
            col = free[0];
            row = free[1];
        }

        HomeItem item = new HomeItem();
        item.type = HomeItem.TYPE_WIDGET;
        item.page = gridPages.indexOf(grid);
        item.col = col;
        item.row = row;
        item.colSpan = colSpan;
        item.rowSpan = rowSpan;
        item.appWidgetId = widgetId;
        homeItems.add(item);
        layoutStore.saveAll(homeItems);

        AppWidgetHostView hostView;
        try {
            hostView = widgetHostController.createView(this, widgetId, info);
        } catch (Exception e) {
            homeItems.remove(item);
            layoutStore.saveAll(homeItems);
            widgetHostController.deleteAppWidgetId(widgetId);
            Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        hostView.setTag(item);
        grid.addView(hostView, grid.gridParams(col, row, colSpan, rowSpan));
    }

    private int[] findFreeArea(HomeGridLayout grid, int colSpan, int rowSpan) {
        finishPopulating();
        // A widget saved for a bigger grid can be wider than this one.
        colSpan = Math.min(colSpan, grid.getColumns());
        rowSpan = Math.min(rowSpan, grid.getRows());
        for (int r = 0; r <= grid.getRows() - rowSpan; r++) {
            for (int c = 0; c <= grid.getColumns() - colSpan; c++) {
                if (grid.isAreaFree(c, r, colSpan, rowSpan, null)) return new int[]{c, r};
            }
        }
        return null;
    }

    // ------------------------------------------------------------- folders

    private AppInfo appForKey(String key) {
        for (AppInfo a : rawApps) if (a.key().equals(key)) {
            return com.piko.launcher.core.AppCustomizationStore.get(this).applyTo(a);
        }
        int slash = key.indexOf('/');
        return slash < 0 ? null : new AppInfo(key.substring(0, slash), key.substring(slash + 1), key.substring(0, slash));
    }

    /** Shortcut being edited while the icon picker is open, and the dialog's icon state. */
    private HomeItem editingShortcut;
    private String editedIconPath;
    private ImageView editIconPreview;

    /** Whether the kind's data is a plain editable value (number, address, URL, query). */
    private static boolean editableTarget(String kind) {
        switch (kind) {
            case "call": case "sms": case "wa": case "wacall": case "copy": case "addcontact":
            case "email": case "addemail": case "copyemail": case "url": case "web":
                return true;
            default:
                return false;
        }
    }

    private void editShortcut(HomeGridLayout grid, HomeItem item, View child) {
        editingShortcut = item;
        editedIconPath = item.iconPath;
        boolean web = "web".equals(item.kind);
        int nl = web ? item.data.indexOf('\n') : -1;
        String target = web ? (nl < 0 ? "" : item.data.substring(nl + 1)) : item.data;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint(R.string.shortcut_name);
        name.setText(item.label);
        box.addView(name);
        EditText value = new EditText(this);
        value.setSingleLine(true);
        value.setHint(web ? R.string.shortcut_query : R.string.shortcut_target);
        value.setText(target);
        if (editableTarget(item.kind)) box.addView(value);

        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        iconRow.setPadding(0, dp(12), 0, 0);
        editIconPreview = new ImageView(this);
        iconRow.addView(editIconPreview, new LinearLayout.LayoutParams(dp(48), dp(48)));
        android.widget.Button choose = new android.widget.Button(this);
        choose.setText(R.string.shortcut_choose_icon);
        choose.setOnClickListener(v -> {
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
            try {
                startActivityForResult(pick, REQ_PICK_SHORTCUT_ICON);
            } catch (Exception e) {
                Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
            }
        });
        iconRow.addView(choose);
        android.widget.Button reset = new android.widget.Button(this);
        reset.setText(R.string.shortcut_reset_icon);
        reset.setOnClickListener(v -> {
            editedIconPath = null;
            refreshEditIconPreview();
        });
        iconRow.addView(reset);
        box.addView(iconRow);
        refreshEditIconPreview();

        track(new AlertDialog.Builder(this)
                .setTitle(R.string.menu_edit_shortcut)
                .setView(box)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    String label = name.getText().toString().trim();
                    if (!com.piko.launcher.util.Compat.isEmpty(label)) item.label = label;
                    String v = value.getText().toString().trim();
                    if (editableTarget(item.kind) && !com.piko.launcher.util.Compat.isEmpty(v)) {
                        if (web) {
                            String engine = nl < 0 ? item.data : item.data.substring(0, nl);
                            item.data = engine + "\n" + v;
                        } else if ("url".equals(item.kind)) {
                            item.data = v.matches("(?i)^[a-z][a-z0-9+.-]*:.*") ? v : "https://" + v;
                        } else {
                            item.data = v;
                        }
                    }
                    item.iconPath = editedIconPath;
                    layoutStore.saveAll(homeItems);
                    ViewGroup.LayoutParams lp = child.getLayoutParams();
                    int index = grid.indexOfChild(child);
                    grid.removeView(child);
                    grid.addView(viewForItem(item), index, lp);
                    editingShortcut = null;
                })
                .setNegativeButton(R.string.action_cancel, (d, w) -> editingShortcut = null)
                .setOnCancelListener(d -> editingShortcut = null)
                .show());
    }

    private void refreshEditIconPreview() {
        if (editIconPreview == null || editingShortcut == null) return;
        android.graphics.Bitmap b = editedIconPath == null ? null : android.graphics.BitmapFactory.decodeFile(editedIconPath);
        if (b != null) {
            com.piko.launcher.util.Compat.setBackground(editIconPreview, null);
            editIconPreview.setPadding(0, 0, 0, 0);
            editIconPreview.setImageBitmap(b);
        } else {
            int pad = dp(8);
            editIconPreview.setBackgroundResource(R.drawable.bg_shortcut_chip);
            editIconPreview.setPadding(pad, pad, pad, pad);
            editIconPreview.setImageResource(HomeIconViewFactory.iconForKind(editingShortcut.kind));
        }
    }

    /** Scales the picked image to a square icon and stores it in app-private storage. */
    private String saveShortcutIcon(android.net.Uri uri) {
        int size = dp(96);
        android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
            android.graphics.BitmapFactory.decodeStream(in, null, opts);
        } catch (Exception e) {
            return null;
        }
        // A camera photo decoded at full size can exhaust the heap.
        opts.inSampleSize = 1;
        while (Math.min(opts.outWidth, opts.outHeight) / (opts.inSampleSize * 2) >= size) opts.inSampleSize *= 2;
        opts.inJustDecodeBounds = false;
        try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
            android.graphics.Bitmap src = android.graphics.BitmapFactory.decodeStream(in, null, opts);
            if (src == null) return null;
            int side = Math.min(src.getWidth(), src.getHeight());
            android.graphics.Bitmap square = android.graphics.Bitmap.createBitmap(src,
                    (src.getWidth() - side) / 2, (src.getHeight() - side) / 2, side, side);
            android.graphics.Bitmap out = android.graphics.Bitmap.createScaledBitmap(square, size, size, true);
            java.io.File dir = new java.io.File(getFilesDir(), "custom_icons");
            dir.mkdirs();
            java.io.File file = new java.io.File(dir, "shortcut_" + System.currentTimeMillis() + ".png");
            try (java.io.OutputStream os = new java.io.FileOutputStream(file)) {
                out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, os);
            }
            return file.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }

    private void renameItem(HomeItem item, View child) {
        EditText input = new EditText(this);
        input.setText(item.label);
        input.setSingleLine(true);
        track(new AlertDialog.Builder(this)
                .setTitle(R.string.menu_rename)
                .setView(input)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (com.piko.launcher.util.Compat.isEmpty(name)) return;
                    item.label = name;
                    layoutStore.saveAll(homeItems);
                    TextView label = child.findViewById(R.id.label);
                    if (label != null) label.setText(name);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show());
    }

    /** Pick an existing folder (or a new one) to move this app into. */
    private void chooseFolder(HomeGridLayout grid, HomeItem app, View child) {
        List<HomeItem> folders = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (HomeItem it : homeItems) {
            if (it.type == HomeItem.TYPE_FOLDER) {
                folders.add(it);
                names.add(it.label);
            }
        }
        names.add(getString(R.string.new_folder));
        track(new AlertDialog.Builder(this)
                .setTitle(R.string.menu_add_to_folder)
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    String key = app.packageName + "/" + app.activityName;
                    if (which < folders.size()) {
                        List<String> children = folders.get(which).children;
                        if (!children.contains(key)) children.add(key);
                        removeHomeItem(grid, app, child);
                        layoutStore.saveAll(homeItems);
                        return;
                    }
                    HomeItem folder = new HomeItem();
                    folder.type = HomeItem.TYPE_FOLDER;
                    folder.label = getString(R.string.folder_default_name);
                    folder.page = app.page;
                    folder.col = app.col;
                    folder.row = app.row;
                    folder.fx = app.fx;
                    folder.fy = app.fy;
                    folder.children.add(key);
                    removeHomeItem(grid, app, child);
                    homeItems.add(folder);
                    layoutStore.saveAll(homeItems);
                    View fv = viewForItem(folder);
                    grid.addView(fv, paramsFor(grid, folder));
                    renameItem(folder, fv);
                })
                .show());
    }

    private void openFolder(HomeItem folder, View anchor) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(8));
        com.piko.launcher.ui.ColumnGrid gridView = new com.piko.launcher.ui.ColumnGrid(this, 4);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(folder.label).setView(box).create();
        int size = dp(36);
        for (String key : new ArrayList<>(folder.children)) {
            AppInfo app = appForKey(key);
            if (app == null) continue;
            View cell = LayoutInflater.from(this).inflate(R.layout.view_home_icon, null, false);
            IconCache.get(this).load(app, (ImageView) cell.findViewById(R.id.icon), size);
            ((TextView) cell.findViewById(R.id.label)).setText(app.label);
            ((TextView) cell.findViewById(R.id.label)).setMaxWidth(dp(64));
            cell.setBackgroundResource(R.drawable.bg_pressable);
            cell.setPadding(dp(6), dp(6), dp(6), dp(6));
            cell.setOnClickListener(v -> {
                dialog.dismiss();
                IntentUtil.launchApp(this, app);
            });
            cell.setOnLongClickListener(v -> {
                Popup menu = new Popup(this, v);
                menu.getMenu().add(0, 1, 0, R.string.menu_remove_from_folder);
                menu.getMenu().add(0, 2, 1, R.string.menu_app_info);
                menu.setOnMenuItemClickListener(m -> {
                    if (m.getItemId() == 1) {
                        dialog.dismiss();
                        HomeItem item = new HomeItem();
                        item.type = HomeItem.TYPE_APP;
                        item.packageName = app.packageName;
                        item.activityName = app.activityName;
                        item.label = app.label;
                        // With no free cell anywhere the app stays in the folder instead of vanishing.
                        if (placeOnHome(item)) {
                            folder.children.remove(key);
                            layoutStore.saveAll(homeItems);
                        }
                    } else {
                        IntentUtil.openAppInfo(this, app.packageName);
                    }
                    return true;
                });
                menu.show();
                return true;
            });
            gridView.addView(cell);
        }
        box.addView(gridView);
        TextView add = new TextView(this);
        add.setText(R.string.folder_add_app);
        add.setTextColor(getResources().getColor(R.color.piko_accent));
        add.setPadding(dp(4), dp(14), dp(4), dp(6));
        add.setOnClickListener(v -> {
            dialog.dismiss();
            showAppChooser((app, view, picker) -> {
                String key = app.packageName + "/" + app.activityName;
                if (!folder.children.contains(key)) folder.children.add(key);
                layoutStore.saveAll(homeItems);
                picker.dismiss();
                openFolder(folder, anchor);
            });
        });
        box.addView(add);
        dialog.show();
        track(dialog);
    }

    private void showHomeItemMenu(HomeGridLayout grid, View child) {
        HomeItem item = (HomeItem) child.getTag();
        Popup menu = new Popup(this, child);
        int id = 0;
        final int idInfo = item.type == HomeItem.TYPE_APP ? ++id : -1;
        final int idEdit = item.type == HomeItem.TYPE_APP ? ++id : -1;
        final int idUninstall = item.type == HomeItem.TYPE_APP ? ++id : -1;
        final int idResize = item.type == HomeItem.TYPE_WIDGET ? ++id : -1;
        final int idName = item.type == HomeItem.TYPE_APP ? ++id : -1;
        final int idMovePage = gridPages.size() > 1 ? ++id : -1;
        final int idFolder = item.type == HomeItem.TYPE_APP ? ++id : -1;
        final int idRename = item.type == HomeItem.TYPE_FOLDER ? ++id : -1;
        final int idEditShortcut = item.type == HomeItem.TYPE_SHORTCUT ? ++id : -1;
        final int idRemove = ++id;

        if (idInfo != -1) menu.getMenu().add(0, idInfo, 0, R.string.menu_app_info);
        if (idEdit != -1) menu.getMenu().add(0, idEdit, 1, R.string.menu_edit_app);
        if (idUninstall != -1) menu.getMenu().add(0, idUninstall, 2, R.string.menu_uninstall);
        if (idResize != -1) menu.getMenu().add(0, idResize, 3, R.string.menu_resize_widget);
        if (idName != -1) menu.getMenu().add(0, idName, 3, com.piko.launcher.core.AppCustomizationStore.get(this)
                .hidesLabel(item.packageName + "/" + item.activityName) ? R.string.menu_show_name : R.string.menu_hide_name);
        if (idMovePage != -1) menu.getMenu().add(0, idMovePage, 4, R.string.menu_add_to_home);
        if (idFolder != -1) menu.getMenu().add(0, idFolder, 4, R.string.menu_add_to_folder);
        if (idRename != -1) menu.getMenu().add(0, idRename, 1, R.string.menu_rename);
        if (idEditShortcut != -1) menu.getMenu().add(0, idEditShortcut, 1, R.string.menu_edit_shortcut);
        menu.getMenu().add(0, idRemove, 5, R.string.menu_remove_from_home);

        menu.setOnMenuItemClickListener(m -> {
            int clicked = m.getItemId();
            if (clicked == idInfo) {
                IntentUtil.openAppInfo(this, item.packageName);
            } else if (clicked == idEdit) {
                com.piko.launcher.ui.settings.AppEditActivity.start(this, toAppInfo(item));
            } else if (clicked == idUninstall) {
                IntentUtil.uninstall(this, item.packageName);
            } else if (clicked == idResize) {
                resizeWidget(grid, item, child);
            } else if (clicked == idName) {
                toggleLabel(child, item);
            } else if (clicked == idMovePage) {
                showMovePagePicker(grid, item, child);
            } else if (clicked == idFolder) {
                chooseFolder(grid, item, child);
            } else if (clicked == idRename) {
                renameItem(item, child);
            } else if (clicked == idEditShortcut) {
                editShortcut(grid, item, child);
            } else if (clicked == idRemove) {
                confirmRemoveHomeItem(grid, item, child);
            }
            return true;
        });
        menu.show();
    }

    /** Drag-to-edge page move: keeps the cell if free on the neighbouring page, else the first free area. */
    private HomeGridLayout moveItemToAdjacentPage(HomeGridLayout source, View child, int direction) {
        HomeItem item = (HomeItem) child.getTag();
        int targetIdx = item.page + direction;
        if (targetIdx < 0) return null;
        if (targetIdx >= gridPages.size()) {
            // Dragged past the last page: grow a fresh one on the fly (up to a sane limit).
            if (gridPages.size() >= 8) return null;
            HomeGridLayout fresh = createGrid(gridPages.size(), prefs.columns(), prefs.rows());
            gridPages.add(fresh);
            populateGridPage(fresh, gridPages.size() - 1);
            pager.addView(fresh);
            prefs.setGridPageCount(gridPages.size());
            buildPageIndicator(gridPages.size());
            updatePageIndicator(pager.getCurrentItem());
        }
        int targetPage = targetIdx;
        HomeGridLayout target = gridForPage(targetPage);
        int[] cell = prefs.freeform() || target.isAreaFree(item.col, item.row, item.colSpan, item.rowSpan, null)
                ? new int[]{item.col, item.row}
                : findFreeArea(target, item.colSpan, item.rowSpan);
        if (cell == null) {
            Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
            return null;
        }
        source.removeView(child);
        item.page = targetPage;
        item.col = cell[0];
        item.row = cell[1];
        layoutStore.saveAll(homeItems);
        target.addView(child, paramsFor(target, item));
        pager.setCurrentItem(targetIdx, true);
        return target;
    }


    // ------------------------------------------------------------ overview

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @android.annotation.TargetApi(3)
    private void buildOverviewBar() {
        overviewBar = new LinearLayout(this);
        overviewBar.setOrientation(LinearLayout.VERTICAL);
        overviewBar.setBackgroundColor(getResources().getColor(R.color.piko_bg));
        overviewBar.setPadding(dp(8), dp(8), dp(8), dp(12));
        overviewBar.setVisibility(View.GONE);

        overviewTitle = new TextView(this);
        overviewTitle.setTextColor(getResources().getColor(R.color.piko_text_secondary));
        overviewTitle.setTextSize(12);
        overviewTitle.setGravity(android.view.Gravity.CENTER);
        overviewTitle.setPadding(0, 0, 0, dp(6));
        overviewTop = new LinearLayout(this);
        overviewTop.setOrientation(LinearLayout.VERTICAL);
        overviewTop.setBackgroundColor(getResources().getColor(R.color.piko_bg));
        overviewTop.setPadding(dp(8), dp(8), dp(8), dp(4));
        overviewTop.setVisibility(View.GONE);
        overviewTop.addView(overviewTitle);

        ovRow = new LinearLayout(this);
        ovRow.setOrientation(LinearLayout.HORIZONTAL);
        ovTidy = ovButton(R.drawable.ic_grid, R.string.ov_tidy, v -> tidyPage());
        ovDefault = ovButton(R.drawable.ic_home, R.string.ov_set_default, v -> {
            prefs.setDefaultPage(pager.getCurrentItem());
            updatePageIndicator(pager.getCurrentItem());
            updateOverviewTitle();
            Toast.makeText(this, R.string.ov_default_set, Toast.LENGTH_SHORT).show();
        });
        ovDelete = ovButton(R.drawable.ic_trash, R.string.ov_delete_page, v -> deletePage());
        ovWidget = ovButton(R.drawable.ic_add_circle, R.string.ov_add_item, v -> {
            startWidgetPicker(pager.getCurrentItem(), 0, 0, null);
        });
        ovStripScroll = new android.widget.HorizontalScrollView(this);
        ovStripScroll.setHorizontalScrollBarEnabled(false);
        com.piko.launcher.util.Compat.setOverscrollNever(ovStripScroll);
        ovStrip = new LinearLayout(this);
        ovStrip.setOrientation(LinearLayout.HORIZONTAL);
        ovStrip.setGravity(android.view.Gravity.CENTER_VERTICAL);
        ovStrip.setPadding(dp(8), dp(2), dp(8), dp(8));
        ovStripScroll.addView(ovStrip);
        overviewBar.addView(ovStripScroll);
        ovRow.addView(ovTidy);
        ovRow.addView(ovDefault);
        ovRow.addView(ovDelete);
        ovRow.addView(ovWidget);
        overviewBar.addView(ovRow);

        FrameLayout root = (FrameLayout) findViewById(R.id.root);

        ovPrev = edgeHint(R.drawable.ic_left, android.view.Gravity.START, 0, v -> pager.setCurrentItem(pager.getCurrentItem() - 1, true));
        ovNext = edgeHint(R.drawable.ic_right, android.view.Gravity.END, 0, v -> pager.setCurrentItem(pager.getCurrentItem() + 1, true));
        ovAddLeft = edgeHint(R.drawable.ic_add_circle, android.view.Gravity.START, 44, v -> addPage(0));
        ovAddPage = edgeHint(R.drawable.ic_add_circle, android.view.Gravity.END, 44, v -> addPage(gridPages.size()));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM);
        ((FrameLayout) findViewById(R.id.root)).addView(overviewBar, lp);
        ((FrameLayout) findViewById(R.id.root)).addView(overviewTop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP));
    }

    private View edgeHint(int iconRes, int gravity, int offsetDp, View.OnClickListener click) {
        ImageView v = new ImageView(this);
        v.setImageResource(iconRes);
        com.piko.launcher.util.Compat.tint(v, getResources().getColor(R.color.piko_text_secondary));
        com.piko.launcher.util.Compat.setAlpha(v, 0.8f);
        v.setVisibility(View.GONE);
        v.setPadding(dp(4), dp(4), dp(4), dp(4));
        v.setOnClickListener(click);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(36), dp(36), gravity | android.view.Gravity.CENTER_VERTICAL);
        lp.setMargins(0, 0, 0, dp(60 - offsetDp * 2));
        ((FrameLayout) findViewById(R.id.root)).addView(v, lp);
        return v;
    }

    private View ovButton(int iconRes, int label, View.OnClickListener click) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(android.view.Gravity.CENTER);
        b.setBackgroundResource(R.drawable.bg_pressable);
        b.setPadding(0, dp(6), 0, dp(6));
        ImageView g = new ImageView(this);
        g.setImageResource(iconRes);
        com.piko.launcher.util.Compat.tint(g, getResources().getColor(R.color.piko_text_primary));
        g.setLayoutParams(new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(10.5f);
        t.setTextColor(getResources().getColor(R.color.piko_text_secondary));
        t.setGravity(android.view.Gravity.CENTER);
        b.addView(g);
        b.addView(t);
        b.setOnClickListener(click);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return b;
    }

    private android.widget.HorizontalScrollView ovStripScroll;
    private LinearLayout ovStrip;
    private View dragCard;
    private float dragStartRawX;
    private int dragFrom = -1;

    /** Rebuilds the row of page thumbnails (tap = edit that page, hold + drag = reorder, trailing + = add). */
    @android.annotation.TargetApi(3)
    private void refreshStrip() {
        if (ovStrip == null || dragCard != null) return;
        int n = gridPages.size();
        int cur = pager.getCurrentItem();
        int home = n > 1 ? defaultIndex() : -1;
        int thumbs = 0;
        for (int i = 0; i < ovStrip.getChildCount(); i++) {
            if (ovStrip.getChildAt(i) instanceof com.piko.launcher.ui.home.PageThumbView) thumbs++;
        }
        if (thumbs == n && ovStrip.getChildCount() > 0) {
            // Same pages: just move the highlight and follow the current page, keeping the scroll smooth.
            for (int i = 0; i < n; i++) {
                ((com.piko.launcher.ui.home.PageThumbView) ovStrip.getChildAt(i))
                        .bind(homeItems, i, prefs.columns(), prefs.rows(), i == cur, i == home);
                com.piko.launcher.util.Compat.setTranslationX(ovStrip.getChildAt(i), 0);
            }
            View c = ovStrip.getChildAt(cur);
            ovStripScroll.smoothScrollTo(Math.max(0, c.getLeft() - (ovStripScroll.getWidth() - c.getWidth()) / 2), 0);
            return;
        }
        ovStrip.removeAllViews();
        for (int i = 0; i < n; i++) {
            final int index = i;
            com.piko.launcher.ui.home.PageThumbView thumb = new com.piko.launcher.ui.home.PageThumbView(this);
            thumb.bind(homeItems, i, prefs.columns(), prefs.rows(), i == cur, i == home);
            thumb.setTag(i);
            thumb.setOnClickListener(v -> pager.setCurrentItem(index, true));
            thumb.setOnLongClickListener(v -> {
                if (gridPages.size() < 2) return false;
                dragCard = v;
                dragFrom = (int) v.getTag();
                dragStartRawX = lastStripRawX;
                dragStartScroll = ovStripScroll.getScrollX();
                dragTarget = dragFrom;
                com.piko.launcher.util.Compat.setElevation(v, dp(8));
                com.piko.launcher.util.Compat.setScale(v, 1.1f);
                ovStripScroll.requestDisallowInterceptTouchEvent(true);
                com.piko.launcher.util.Compat.haptic(v, android.view.HapticFeedbackConstants.LONG_PRESS);
                return true;
            });
            thumb.setOnTouchListener((v, ev) -> {
                lastStripRawX = ev.getRawX();
                if (dragCard != v) return false;
                switch (com.piko.launcher.util.Compat.actionMasked(ev)) {
                    case MotionEvent.ACTION_MOVE: dragStripCard(ev.getRawX()); return true;
                    case MotionEvent.ACTION_CANCEL: dragTarget = dragFrom; // fall through: put it back
                    case MotionEvent.ACTION_UP: dropStripCard(); return true;
                }
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(52), dp(104));
            lp.setMargins(dp(5), 0, dp(5), 0);
            ovStrip.addView(thumb, lp);
        }
        if (n < 8) {
            ImageView plus = new ImageView(this);
            plus.setImageResource(R.drawable.ic_add_circle);
            com.piko.launcher.util.Compat.tint(plus, getResources().getColor(R.color.piko_accent));
            plus.setPadding(dp(14), dp(14), dp(14), dp(14));
            plus.setBackgroundResource(R.drawable.bg_pressable);
            plus.setOnClickListener(v -> addPage(gridPages.size()));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(52), dp(52));
            lp.setMargins(dp(5), 0, dp(5), 0);
            ovStrip.addView(plus, lp);
        }
        final int sel = cur;
        ovStripScroll.post(() -> {
            View c = ovStrip.getChildAt(sel);
            if (c != null) ovStripScroll.smoothScrollTo(Math.max(0, c.getLeft() - (ovStripScroll.getWidth() - c.getWidth()) / 2), 0);
        });
    }

    private float lastStripRawX;

    private int dragTarget;
    private int dragStartScroll;

    private void dragStripCard(float rawX) {
        float slot = dragCard.getWidth() + dp(10);
        float dx = rawX - dragStartRawX + (ovStripScroll.getScrollX() - dragStartScroll);
        com.piko.launcher.util.Compat.setTranslationX(dragCard, dx);
        // Other cards slide aside, so the dragged view itself is never re-parented mid-gesture.
        dragTarget = Math.max(0, Math.min(gridPages.size() - 1, Math.round(dragFrom + dx / slot)));
        for (int i = 0; i < gridPages.size(); i++) {
            if (i == dragFrom) continue;
            View c = ovStrip.getChildAt(i);
            float shift = 0;
            if (dragFrom < dragTarget && i > dragFrom && i <= dragTarget) shift = -slot;
            else if (dragFrom > dragTarget && i >= dragTarget && i < dragFrom) shift = slot;
            com.piko.launcher.util.Compat.animate(c).translationX(shift).setDuration(120).start();
        }
        // Keep the strip scrolling while the finger sits at an edge.
        int[] loc = new int[2];
        ovStripScroll.getLocationOnScreen(loc);
        if (rawX < loc[0] + dp(40)) ovStripScroll.scrollBy(-dp(8), 0);
        else if (rawX > loc[0] + ovStripScroll.getWidth() - dp(40)) ovStripScroll.scrollBy(dp(8), 0);
    }

    private void dropStripCard() {
        int to = dragTarget;
        int from = dragFrom;
        com.piko.launcher.util.Compat.setElevation(dragCard, 0);
        com.piko.launcher.util.Compat.setScale(dragCard, 1f);
        // Still-running slide animations would overwrite the positions the strip gets below.
        for (int i = 0; i < ovStrip.getChildCount(); i++) com.piko.launcher.util.Compat.animate(ovStrip.getChildAt(i)).cancel();
        dragCard = null;
        dragFrom = -1;
        if (to == from) {
            refreshStrip();
            return;
        }
        int[] map = new int[gridPages.size()];
        for (int i = 0; i < map.length; i++) {
            int v = i;
            if (i == from) v = to;
            else if (from < to && i > from && i <= to) v = i - 1;
            else if (from > to && i >= to && i < from) v = i + 1;
            map[i] = v;
        }
        for (HomeItem it : homeItems) if (it.page >= 0 && it.page < map.length) it.page = map[it.page];
        prefs.setDefaultPage(map[Math.min(prefs.defaultPage(), map.length - 1)]);
        rebuildGridPages(gridPages.size(), to);
    }

    private float ovDownX, ovDownY;
    private boolean ovTap;

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (com.piko.launcher.util.Compat.actionMasked(ev) == MotionEvent.ACTION_DOWN) {
            if (prefs.layoutRevision() != builtLayoutRevision) {
                // A shortcut was installed while Piko was in front; editing the old list would drop it.
                com.piko.launcher.util.Compat.recreate(this);
                return true;
            }
            finishPopulating();
        }
        if (overview) {
            switch (com.piko.launcher.util.Compat.actionMasked(ev)) {
                case MotionEvent.ACTION_DOWN: {
                    android.graphics.Rect r = new android.graphics.Rect();
                    ovTap = pagerRoot.getGlobalVisibleRect(r) && r.contains((int) ev.getRawX(), (int) ev.getRawY());
                    ovDownX = ev.getRawX();
                    ovDownY = ev.getRawY();
                    break;
                }
                case MotionEvent.ACTION_MOVE:
                    if (ovTap && Math.hypot(ev.getRawX() - ovDownX, ev.getRawY() - ovDownY) > dp(10)) ovTap = false;
                    break;
                case MotionEvent.ACTION_UP:
                    if (ovTap && placingWidgetId >= 0 && ev.getEventTime() - ev.getDownTime() < 400) {
                        ovTap = false;
                        if (placeWidgetAtTap(ev.getRawX(), ev.getRawY())) return true;
                    }
                    if (ovTap && ev.getEventTime() - ev.getDownTime() < 400) {
                        ovTap = false;
                        MotionEvent c = MotionEvent.obtain(ev);
                        c.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(c);
                        c.recycle();
                        exitOverview();
                        return true;
                    }
                    break;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void enterOverview() {
        if (overview) return;
        if (overviewBar == null) buildOverviewBar();
        overview = true;
        for (HomeGridLayout g : gridPages) g.setLongPressEnabled(false);
        searchInput.clearFocus();
        hideKeyboard();
        pagerRoot.setBackgroundResource(R.drawable.bg_page_card);
        com.piko.launcher.util.Compat.setAlpha(overviewBar, 0f);
        overviewBar.setVisibility(View.VISIBLE);
        com.piko.launcher.util.Compat.animate(overviewBar).alpha(1f).setDuration(240).start();
        com.piko.launcher.util.Compat.setAlpha(overviewTop, 0f);
        overviewTop.setVisibility(View.VISIBLE);
        com.piko.launcher.util.Compat.animate(overviewTop).alpha(1f).setDuration(240).start();
        // Fit the zoomed page into whatever the top strip and bottom buttons leave free.
        View rootView = findViewById(R.id.root);
        rootView.post(() -> {
            if (!overview) return;
            overviewTop.measure(View.MeasureSpec.makeMeasureSpec(rootView.getWidth(), View.MeasureSpec.EXACTLY), 0);
            overviewBar.measure(View.MeasureSpec.makeMeasureSpec(rootView.getWidth(), View.MeasureSpec.EXACTLY), 0);
            int top = overviewTop.getMeasuredHeight(), bottom = overviewBar.getMeasuredHeight();
            float rh = Math.max(1, pagerRoot.getHeight());
            float scale = Math.max(0.5f, Math.min(0.9f, (rootView.getHeight() - top - bottom - dp(12)) / rh));
            float ty = (top - bottom) / 2f;
            com.piko.launcher.util.Compat.animate(pagerRoot).scaleX(scale).scaleY(scale).translationY(ty).setDuration(240)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        });
        com.piko.launcher.util.Compat.haptic(pager, android.view.HapticFeedbackConstants.LONG_PRESS);
        updateOverviewTitle();
    }

    private void exitOverview() {
        if (!overview) return;
        overview = false;
        if (dragCard != null) {
            dragTarget = dragFrom;
            dropStripCard();
        }
        cancelPlacing();
        for (HomeGridLayout g : gridPages) g.setLongPressEnabled(true);
        com.piko.launcher.util.Compat.animate(pagerRoot).scaleX(1f).scaleY(1f).translationY(0f).setDuration(220)
                .withEndAction(() -> {
                    if (!overview) com.piko.launcher.util.Compat.setBackground(pagerRoot, null);
                }).start();
        com.piko.launcher.util.Compat.animate(overviewBar).alpha(0f).setDuration(180).withEndAction(() -> {
            if (!overview) overviewBar.setVisibility(View.GONE);
        }).start();
        com.piko.launcher.util.Compat.animate(overviewTop).alpha(0f).setDuration(180).withEndAction(() -> {
            if (!overview) overviewTop.setVisibility(View.GONE);
        }).start();
        ovAddPage.setVisibility(View.GONE);
        ovAddLeft.setVisibility(View.GONE);
        ovPrev.setVisibility(View.GONE);
        ovNext.setVisibility(View.GONE);
    }

    private void updateOverviewTitle() {
        if (overviewTitle == null) return;
        int idx = pager.getCurrentItem();
        int n = gridPages.size();
        boolean isDefault = n == 1 || idx == defaultIndex();
        String name = n == 1 ? "Home" : "Page " + (idx + 1) + " of " + n;
        overviewTitle.setText(isDefault && n > 1 ? name + " · default" : name);
        if (!overview) return;
        boolean hasItems = false;
        for (HomeItem it : homeItems) if (it.page == idx) { hasItems = true; break; }
        ovTidy.setVisibility(hasItems ? View.VISIBLE : View.GONE);
        ovDefault.setVisibility(isDefault ? View.GONE : View.VISIBLE);
        ovDelete.setVisibility(n > 1 ? View.VISIBLE : View.GONE);
        ovWidget.setVisibility(View.VISIBLE);
        boolean room = n < 8;
        ovAddPage.setVisibility(View.GONE);
        ovAddLeft.setVisibility(View.GONE);
        ovPrev.setVisibility(View.GONE);
        ovNext.setVisibility(View.GONE);
        refreshStrip();
    }

    private int defaultIndex() {
        return Math.max(0, Math.min(prefs.defaultPage(), gridPages.size() - 1));
    }

    /** Rebuilds every grid page from {@link #homeItems} after a structural change, then focuses one. */
    private void rebuildGridPages(int count, int focusIndex) {
        for (HomeGridLayout g : gridPages) pager.removeView(g);
        gridPages.clear();
        unpopulated.clear();
        prefs.setGridPageCount(count);
        for (int i = 0; i < count; i++) {
            HomeGridLayout grid = createGrid(i, prefs.columns(), prefs.rows());
            gridPages.add(grid);
            populateGridPage(grid, i);
            pager.addView(grid);
        }
        buildPageIndicator(count);
        layoutStore.saveAll(homeItems);
        pager.setCurrentItem(Math.max(0, Math.min(focusIndex, count - 1)), false);
        updatePageIndicator(pager.getCurrentItem());
        updateOverviewTitle();
    }

    /** Inserts an empty grid page at {@code at} (0-based among grid pages) and shows it. */
    private void addPage(int at) {
        if (gridPages.size() >= 8) {
            Toast.makeText(this, "Up to 8 pages", Toast.LENGTH_SHORT).show();
            return;
        }
        for (HomeItem it : homeItems) if (it.page >= at) it.page++;
        if (prefs.defaultPage() >= at) prefs.setDefaultPage(prefs.defaultPage() + 1);
        rebuildGridPages(gridPages.size() + 1, at);
    }

    private void deletePage() {
        final int g = pager.getCurrentItem();
        if (gridPages.size() <= 1) {
            Toast.makeText(this, "Can't delete the last page", Toast.LENGTH_SHORT).show();
            return;
        }
        int n = 0;
        for (HomeItem it : homeItems) if (it.page == g) n++;
        final int count = n;
        android.content.DialogInterface.OnClickListener doDelete = (d, w) -> {
                    List<HomeItem> keep = new ArrayList<>();
                    for (HomeItem it : homeItems) {
                        if (it.page == g) {
                            if (it.type == HomeItem.TYPE_WIDGET) widgetHostController.deleteAppWidgetId(it.appWidgetId);
                        } else {
                            if (it.page > g) it.page--;
                            keep.add(it);
                        }
                    }
                    homeItems = keep;
                    int def = prefs.defaultPage();
                    prefs.setDefaultPage(def > g ? def - 1 : def == g ? 0 : def);
                    rebuildGridPages(gridPages.size() - 1, Math.min(g, gridPages.size() - 2));
        };
        if (count == 0) {
            doDelete.onClick(null, 0);
            return;
        }
        track(new AlertDialog.Builder(this)
                .setTitle("Delete page " + (g + 1) + "?")
                .setMessage(count + " item(s) on it will be removed.")
                .setPositiveButton(R.string.action_remove, doDelete)
                .setNegativeButton(R.string.action_cancel, null)
                .show());
    }

    private void movePage(int dir) {
        int g = pager.getCurrentItem();
        int t = g + dir;
        if (t < 0 || t >= gridPages.size()) return;
        for (HomeItem it : homeItems) {
            if (it.page == g) it.page = t;
            else if (it.page == t) it.page = g;
        }
        rebuildGridPages(gridPages.size(), t);
    }

    /** Snaps every item on the page back onto the grid, top-to-bottom and left-to-right. */
    private void tidyPage() {
        int g = pager.getCurrentItem();
        final int cols = prefs.columns(), rws = prefs.rows();
        final float cw = 1f / cols, rh = 1f / rws;
        List<HomeItem> onPage = new ArrayList<>();
        for (HomeItem it : homeItems) if (it.page == g) onPage.add(it);
        java.util.Collections.sort(onPage, (a, b) -> {
            float ay = a.fy >= 0 ? a.fy : a.row * rh, by = b.fy >= 0 ? b.fy : b.row * rh;
            int rowA = Math.round(ay / rh), rowB = Math.round(by / rh);
            if (rowA != rowB) return rowA - rowB;
            float ax = a.fx >= 0 ? a.fx : a.col * cw, bx = b.fx >= 0 ? b.fx : b.col * cw;
            return Float.compare(ax, bx);
        });
        boolean[][] used = new boolean[rws][cols];
        for (HomeItem it : onPage) {
            it.colSpan = Math.min(it.colSpan, cols);
            it.rowSpan = Math.min(it.rowSpan, rws);
            float fx = it.fx, fy = it.fy, fw = it.fw, fh = it.fh;
            it.fx = it.fy = -1f;
            it.fw = it.fh = -1f;
            boolean placed = false;
            for (int r = 0; r + it.rowSpan <= rws && !placed; r++) {
                for (int c = 0; c + it.colSpan <= cols && !placed; c++) {
                    boolean free = true;
                    for (int rr = r; rr < r + it.rowSpan && free; rr++)
                        for (int cc = c; cc < c + it.colSpan; cc++) if (used[rr][cc]) { free = false; break; }
                    if (!free) continue;
                    for (int rr = r; rr < r + it.rowSpan; rr++)
                        for (int cc = c; cc < c + it.colSpan; cc++) used[rr][cc] = true;
                    it.col = c;
                    it.row = r;
                    placed = true;
                }
            }
            if (!placed) {
                // Free-form pages can hold more than the grid has cells for: leave the rest where it was.
                it.fx = fx;
                it.fy = fy;
                it.fw = fw;
                it.fh = fh;
            }
        }
        rebuildGridPages(gridPages.size(), g);
        Toast.makeText(this, "Page tidied", Toast.LENGTH_SHORT).show();
    }

    private void resizeWidget(HomeGridLayout grid, HomeItem item, View child) {
        grid.startResize(child);
        Toast.makeText(this, R.string.resize_hint, Toast.LENGTH_SHORT).show();
    }

    private void showMovePagePicker(HomeGridLayout sourceGrid, HomeItem item, View child) {
        String[] labels = new String[gridPages.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = getString(R.string.page_home) + " " + (i + 1);
        track(new AlertDialog.Builder(this)
                .setItems(labels, (dialog, which) -> {
                    if (which == item.page) return;
                    HomeGridLayout targetGrid = gridPages.get(which);
                    int[] free = findFreeArea(targetGrid, item.colSpan, item.rowSpan);
                    if (free == null) {
                        Toast.makeText(this, R.string.widget_add_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    sourceGrid.removeView(child);
                    item.page = which;
                    item.col = free[0];
                    item.row = free[1];
                    item.fx = item.fy = -1f; // the old page's free-form spot would come back after a restart
                    layoutStore.saveAll(homeItems);
                    targetGrid.addView(child, paramsFor(targetGrid, item));
                })
                .show());
    }

    private void confirmRemoveHomeItem(HomeGridLayout grid, HomeItem item, View child) {
        track(new AlertDialog.Builder(this)
                .setTitle(R.string.confirm_remove_home_item_title)
                .setPositiveButton(R.string.action_remove, (dialog, which) -> removeHomeItem(grid, item, child))
                .setNegativeButton(R.string.action_cancel, null)
                .show());
    }

    private void removeHomeItem(HomeGridLayout grid, HomeItem item, View child) {
        homeItems.remove(item);
        layoutStore.saveAll(homeItems);
        grid.removeView(child);
        if (item.type == HomeItem.TYPE_WIDGET) {
            widgetHostController.deleteAppWidgetId(item.appWidgetId);
        }
    }

    private AppInfo toAppInfo(HomeItem item) {
        return new AppInfo(item.packageName, item.activityName, item.label);
    }

    // ---------------------------------------------------------- shortcuts row

    private String initials(String name) {
        if (name == null || com.piko.launcher.util.Compat.isEmpty(name)) return "?";
        return name.trim().substring(0, 1).toUpperCase();
    }

    private void doCall(String number) {
        if (prefs.directCall()) {
            if (PermissionUtil.has(this, android.Manifest.permission.CALL_PHONE)) {
                call(number, true);
            } else {
                pendingDirectCallNumber = number;
                PermissionUtil.requestCallPhone(this);
            }
        } else {
            call(number, false);
        }
    }

    /** Tablets may have no dialer at all. */
    private void call(String number, boolean direct) {
        try {
            if (direct) IntentUtil.callDirect(this, number);
            else IntentUtil.dial(this, number);
        } catch (Exception e) {
            Toast.makeText(this, R.string.no_results, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PermissionUtil.REQ_CALL_PHONE && pendingDirectCallNumber != null) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                call(pendingDirectCallNumber, true);
            } else {
                Toast.makeText(this, R.string.permission_call_denied, Toast.LENGTH_SHORT).show();
                call(pendingDirectCallNumber, false);
            }
            pendingDirectCallNumber = null;
        }
        if (requestCode == PermissionUtil.REQ_CONTACTS) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                ContactIndexer.get(this).loadAsync();
            }
        }
    }

    // -------------------------------------------------------------- index

    private java.util.Set<String> appliedHidden;

    /** Customised apps minus the ones the user hid from search. */
    private List<AppInfo> visibleApps() {
        java.util.Set<String> hidden = prefs.hiddenApps();
        appliedHidden = hidden;
        List<AppInfo> all = com.piko.launcher.core.AppCustomizationStore.get(this).applyAll(rawApps);
        if (com.piko.launcher.util.Compat.isEmpty(hidden)) return all;
        List<AppInfo> result = new ArrayList<>(all.size());
        for (AppInfo app : all) if (!hidden.contains(app.key())) result.add(app);
        return result;
    }

    @Override
    public void onIndexReady(List<AppInfo> apps) {
        rawApps = apps;
        currentApps = visibleApps();
        refreshSearch();
    }

    @Override
    public void onContactsReady(List<ContactInfo> contacts) {
        currentContacts = contacts;
        refreshSearch();
    }

    // ------------------------------------------------------------ lifecycle

    @Override
    protected void onResume() {
        super.onResume();
        if (prefs.layoutRevision() != builtLayoutRevision) {
            com.piko.launcher.util.Compat.recreate(this);
            return;
        }
        widgetHostController.startListening();
        webEngines = null;
        // App edits bump the layout revision; only the hidden list can change without a rebuild.
        if (!prefs.hiddenApps().equals(appliedHidden)) currentApps = visibleApps();
        refreshSearch();
    }

    @Override
    protected void onPause() {
        super.onPause();
        widgetHostController.stopListening();
        for (HomeGridLayout g : gridPages) g.stopResize();
        cancelPlacing();
        if (searchInput != null && !com.piko.launcher.util.Compat.isChangingConfigurations(this)) searchInput.setText("");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        closeDialogs(true);
        Popup.dismissLast();
        for (HomeGridLayout g : gridPages) g.stopResize();
        exitOverview();
        if (pager != null) pager.setCurrentItem(defaultIndex(), false);
        if (searchInput != null) {
            searchInput.setText("");
            if (prefs.autoFocusKeyboard()) focusSearch();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && prefs.autoFocusKeyboard() && pager != null && pager.getCurrentItem() == defaultIndex()) {
            focusSearch();
        }
    }

    private void focusSearch() {
        if (searchInput == null || overview) return;
        searchInput.requestFocus();
        searchInput.post(() -> {
            com.piko.launcher.util.Compat.showKeyboard(searchInput);
        });
    }

    private void hideKeyboard() {
        com.piko.launcher.util.Compat.hideKeyboard(searchInput);
    }

    @Override
    public void onBackPressed() {
        if (overview) {
            exitOverview();
            return;
        }
        if (searchInput != null && searchInput.getText().length() > 0) {
            searchInput.setText("");
            return;
        }
        if (pager != null && pager.getCurrentItem() != defaultIndex()) {
            pager.setCurrentItem(defaultIndex(), true);
            return;
        }
        // Home is never "closed" by back — matches standard launcher behaviour.
    }
}
