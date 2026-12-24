package com.piko.launcher.core;

import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;

import com.piko.launcher.util.PermissionUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Builds and maintains the in-memory phone-contact index so search can match
 * people by name, not just apps. Loading is a no-op (empty result) until
 * READ_CONTACTS is granted; callers just re-invoke {@link #loadAsync} once
 * the permission comes through.
 */
public final class ContactIndexer {

    public interface Listener {
        void onContactsReady(List<ContactInfo> contacts);
    }

    private static ContactIndexer instance;

    private final Context appContext;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /** Never modified once assigned; null until the first load. */
    private volatile List<ContactInfo> contacts;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean queued = new AtomicBoolean(false);
    private final Runnable reload = this::loadAsync;
    private static final long SETTLE_MS = 500;
    private final AtomicBoolean observerRegistered = new AtomicBoolean(false);

    private ContactIndexer(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public static synchronized ContactIndexer get(Context context) {
        if (instance == null) instance = new ContactIndexer(context);
        return instance;
    }

    public List<ContactInfo> snapshot() {
        List<ContactInfo> current = contacts;
        return current == null ? new ArrayList<>() : new ArrayList<>(current);
    }

    public void addListener(Listener l) {
        listeners.add(l);
        if (contacts != null) l.onContactsReady(snapshot());
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public void loadAsync() {
        if (!PermissionUtil.has(appContext, android.Manifest.permission.READ_CONTACTS)) {
            publish(new ArrayList<>());
            return;
        }
        registerContentObserver();
        if (!queued.compareAndSet(false, true)) return;   // one that hasn't started yet will see the latest state
        executor.execute(() -> {
            queued.set(false);
            try {
                publish(queryAllContacts());
            } catch (SecurityException e) {
                publish(new ArrayList<>());   // permission revoked between the check and the query
            } catch (RuntimeException e) {
                // The contacts provider itself failed: keep what we have.
                if (contacts == null) publish(new ArrayList<>());
            }
        });
    }

    private synchronized void publish(List<ContactInfo> fresh) {
        if (sameContacts(contacts, fresh)) return;
        contacts = fresh;
        mainHandler.post(() -> {
            for (Listener l : listeners) l.onContactsReady(new ArrayList<>(fresh));
        });
    }

    private static boolean sameContacts(List<ContactInfo> a, List<ContactInfo> b) {
        if (a == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            ContactInfo x = a.get(i), y = b.get(i);
            if (x.contactId != y.contactId || !x.name.equals(y.name) || !x.phoneNumber.equals(y.phoneNumber)) return false;
        }
        return true;
    }

    private List<ContactInfo> queryAllContacts() {
        if (android.os.Build.VERSION.SDK_INT < 5) return new ArrayList<>();
        Map<Long, ContactInfo> byContactId = new LinkedHashMap<>();
        String[] projection = {
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
        };
        try (Cursor cursor = appContext.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    long id = cursor.getLong(0);
                    if (byContactId.containsKey(id)) continue; // keep first (primary-ish) number only
                    String name = cursor.getString(1);
                    String number = cursor.getString(2);
                    if (name == null || number == null) continue;
                    byContactId.put(id, new ContactInfo(id, name, number));
                }
            }
        }
        return new ArrayList<>(byContactId.values());
    }

    private void registerContentObserver() {
        if (android.os.Build.VERSION.SDK_INT < 5 || !observerRegistered.compareAndSet(false, true)) return;
        appContext.getContentResolver().registerContentObserver(
                ContactsContract.Contacts.CONTENT_URI, true,
                new ContentObserver(mainHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        // A sync reports every contact on its own; read them once it pauses.
                        mainHandler.removeCallbacks(reload);
                        mainHandler.postDelayed(reload, SETTLE_MS);
                    }
                });
    }
}
