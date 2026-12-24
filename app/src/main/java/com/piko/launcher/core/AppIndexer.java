package com.piko.launcher.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Builds and maintains the in-memory app index, always off the UI thread.
 * The previous run's index is read back from a file first, so search works
 * right after start; the package manager is then asked for the real list,
 * and again whenever packages or the language change.
 */
public final class AppIndexer {

    public interface Listener {
        void onIndexReady(List<AppInfo> apps);
    }

    private static AppIndexer instance;

    private final Context appContext;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    /** Never modified once assigned; null until the first load. */
    private volatile List<AppInfo> apps;
    private final AtomicBoolean queued = new AtomicBoolean(false);
    private final Runnable reload = this::loadAsync;

    private static final long SETTLE_MS = 300, REFRESH_MS = 1000, RETRY_MS = 2000;
    private static final int MAX_RETRIES = 3;
    // Executor thread only:
    private int failures;
    private String savedLocale;

    private AppIndexer(Context context) {
        this.appContext = context.getApplicationContext();
        registerPackageReceiver();
    }

    public static synchronized AppIndexer get(Context context) {
        if (instance == null) instance = new AppIndexer(context);
        return instance;
    }

    public boolean isLoaded() {
        return apps != null;
    }

    public List<AppInfo> snapshot() {
        List<AppInfo> current = apps;
        return current == null ? new ArrayList<>() : new ArrayList<>(current);
    }

    public void addListener(Listener l) {
        listeners.add(l);
        if (isLoaded()) l.onIndexReady(snapshot());
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public void loadAsync() {
        if (!queued.compareAndSet(false, true)) return;   // one that hasn't started yet will see the latest state
        executor.execute(() -> {
            queued.set(false);
            String locale = locale();
            if (apps == null) {
                List<AppInfo> cached = AppIndexFile.read(appContext, locale);
                if (cached != null) {
                    savedLocale = locale;
                    publish(cached);
                    // Reading every label holds locks the UI thread needs for its first frame.
                    mainHandler.postDelayed(reload, REFRESH_MS);
                    return;
                }
            }
            List<AppInfo> fresh;
            try {
                fresh = queryAllApps();
                failures = 0;
            } catch (RuntimeException e) {   // package manager busy or restarting
                if (++failures <= MAX_RETRIES) mainHandler.postDelayed(reload, RETRY_MS);
                return;
            }
            boolean changed = !sameApps(apps, fresh);
            if (changed) publish(fresh);
            if (changed || !locale.equals(savedLocale)) AppIndexFile.write(appContext, locale, fresh);
            savedLocale = locale;
        });
    }

    private static String locale() {
        return android.os.Build.VERSION.SDK_INT >= 24
                ? android.os.LocaleList.getDefault().toLanguageTags() : java.util.Locale.getDefault().toString();
    }

    private static boolean sameApps(List<AppInfo> a, List<AppInfo> b) {
        if (a == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).equals(b.get(i)) || !a.get(i).label.equals(b.get(i).label)) return false;
        }
        return true;
    }

    private void publish(List<AppInfo> list) {
        apps = list;
        mainHandler.post(() -> {
            for (Listener l : listeners) l.onIndexReady(new ArrayList<>(list));
        });
    }

    private List<AppInfo> queryAllApps() {
        PackageManager pm = appContext.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(main, 0);

        List<AppInfo> result = new ArrayList<>(resolved.size());
        for (ResolveInfo ri : resolved) {
            String label;
            try {
                label = String.valueOf(ri.loadLabel(pm));
            } catch (RuntimeException e) {   // one broken app must not hide the others
                label = ri.activityInfo.packageName;
            }
            AppInfo info = new AppInfo(ri.activityInfo.packageName, ri.activityInfo.name, label);
            result.add(info);
        }
        Collections.sort(result, (a, b) -> {
            int c = a.labelLower.compareTo(b.labelLower);
            return c != 0 ? c : a.key().compareTo(b.key());
        });
        return result;
    }

    /** Updates come as several broadcasts, often for several apps; wait for a quiet moment. */
    private void reloadSoon() {
        mainHandler.removeCallbacks(reload);
        mainHandler.postDelayed(reload, SETTLE_MS);
    }

    private void registerPackageReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addDataScheme("package");
        appContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String pkg = intent.getData() == null ? null : intent.getData().getSchemeSpecificPart();
                boolean removed = Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction());
                // First half of an update: the app is back in a moment, don't make it vanish meanwhile.
                if (removed && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
                if (pkg != null) IconCache.get(appContext).onPackageChanged(pkg, removed);
                reloadSoon();
            }
        }, filter);

        // These carry no package: URI, so they need a filter without the scheme.
        IntentFilter other = new IntentFilter();
        other.addAction("android.intent.action.LOCALE_CHANGED");
        other.addAction("android.intent.action.EXTERNAL_APPLICATIONS_AVAILABLE");
        other.addAction("android.intent.action.EXTERNAL_APPLICATIONS_UNAVAILABLE");
        appContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                reloadSoon();
            }
        }, other);
    }
}
