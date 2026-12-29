package io.github.thd2020.pinyinsearch.adapters;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.util.Log;
import io.github.thd2020.pinyinsearch.PinyinSearchModule;
import io.github.thd2020.pinyinsearch.core.PinyinDict;
import io.github.thd2020.pinyinsearch.core.PinyinMatcher;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared process-lifetime CJK index caches for Contacts and MediaStore Files,
 * backed by {@link ContentObserver} dirty counters with TTL fallback and atomic
 * immutable snapshots.
 *
 * <p>Used by both {@link PixelSearchAdapter} and {@link LawnchairAdapter}.
 */
public final class CjkMediaCache {
    private static final String TAG = PinyinSearchModule.TAG;

    private static final long CONTACTS_TTL_MS = 60_000L;
    private static final long FILES_TTL_MS = 120_000L;

    /** Guards ContentResolver hooks against recursing on cache-population queries. */
    public static final ThreadLocal<Boolean> IN_INTERNAL_QUERY = new ThreadLocal<>();

    public static final class ContactEntry {
        public final String id;
        public final long numericId;
        public final String displayName;
        public final String photoUri;
        public final int starred;
        public final String sortKey;
        public final PinyinMatcher.PinyinKey key;

        ContactEntry(String id, long numericId, String displayName, String photoUri, int starred, String sortKey) {
            this.id = id;
            this.numericId = numericId;
            this.displayName = displayName;
            this.photoUri = photoUri;
            this.starred = starred;
            this.sortKey = sortKey != null ? sortKey : "";
            this.key = PinyinMatcher.getKey(displayName);
        }
    }

    public static final class FileEntry {
        public final long id;
        public final String displayName;
        public final String mime;
        public final int mediaType;
        public final String path;
        public final long dateAdded;
        public final boolean isHidden;
        public final PinyinMatcher.PinyinKey key;

        FileEntry(long id, String displayName, String mime, int mediaType, String path, long dateAdded) {
            this.id = id;
            this.displayName = displayName;
            this.mime = mime;
            this.mediaType = mediaType;
            this.path = path;
            this.dateAdded = dateAdded;
            this.isHidden = displayName.startsWith(".");
            this.key = PinyinMatcher.getKey(displayName);
        }
    }

    private static final class ContactsSnapshot {
        final List<ContactEntry> entries;
        final boolean requirePhone;
        final long loadedAt;
        final int loadedGen;

        ContactsSnapshot(List<ContactEntry> entries, boolean requirePhone, long loadedAt, int loadedGen) {
            this.entries = entries;
            this.requirePhone = requirePhone;
            this.loadedAt = loadedAt;
            this.loadedGen = loadedGen;
        }
    }

    private static final class FilesSnapshot {
        final List<FileEntry> entries;
        final long loadedAt;
        final int loadedGen;

        FilesSnapshot(List<FileEntry> entries, long loadedAt, int loadedGen) {
            this.entries = entries;
            this.loadedAt = loadedAt;
            this.loadedGen = loadedGen;
        }
    }

    private static final Object CONTACTS_LOCK = new Object();
    private static volatile ContactsSnapshot contactsSnap;
    private static final AtomicInteger contactsGen = new AtomicInteger(1);
    private static final AtomicBoolean contactsObserverRegistered = new AtomicBoolean(false);

    private static final Object FILES_LOCK = new Object();
    private static volatile FilesSnapshot filesSnap;
    private static final AtomicInteger filesGen = new AtomicInteger(1);
    private static final AtomicBoolean filesObserverRegistered = new AtomicBoolean(false);

    private static final AtomicBoolean warmUpStarted = new AtomicBoolean(false);

    private CjkMediaCache() {}

    public static boolean hasContactsPermission(Context context) {
        if (context == null) return false;
        return context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasStoragePermission(Context context) {
        if (context == null) return false;
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= 34
                && context.checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                        == PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            return context.checkSelfPermission("android.permission.READ_MEDIA_IMAGES") == PackageManager.PERMISSION_GRANTED
                    || context.checkSelfPermission("android.permission.READ_MEDIA_VIDEO") == PackageManager.PERMISSION_GRANTED
                    || context.checkSelfPermission("android.permission.READ_MEDIA_AUDIO") == PackageManager.PERMISSION_GRANTED;
        }
        return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    public static void warmUpAsync(final Context appContext, final boolean preloadMedia, final boolean requirePhone) {
        if (appContext == null || !warmUpStarted.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    long t0 = System.nanoTime();
                    PinyinDict.warmUp();
                    if (preloadMedia) {
                        ContentResolver resolver = appContext.getContentResolver();
                        if (resolver != null) {
                            if (hasContactsPermission(appContext)) {
                                ensureContactsObserver(resolver);
                                getCjkContacts(resolver, requirePhone);
                            }
                            if (hasStoragePermission(appContext)) {
                                ensureFilesObserver(resolver);
                                getCjkFiles(appContext, resolver);
                            }
                        }
                    }
                    long ms = (System.nanoTime() - t0) / 1_000_000L;
                    ContactsSnapshot cs = contactsSnap;
                    FilesSnapshot fs = filesSnap;
                    Log.i(TAG, "Warm-up completed in " + ms + "ms"
                            + " (contacts=" + (cs != null ? cs.entries.size() : 0)
                            + ", files=" + (fs != null ? fs.entries.size() : 0) + ")");
                } catch (Throwable tr) {
                    Log.w(TAG, "Warm-up note: " + tr.getMessage());
                }
            }
        }, "pinyin-search-warmup");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    private static void ensureContactsObserver(ContentResolver resolver) {
        if (resolver == null || !contactsObserverRegistered.compareAndSet(false, true)) {
            return;
        }
        try {
            Looper looper = Looper.getMainLooper();
            Handler handler = looper != null ? new Handler(looper) : null;
            resolver.registerContentObserver(
                    ContactsContract.Contacts.CONTENT_URI,
                    true,
                    new ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            contactsGen.incrementAndGet();
                        }

                        @Override
                        public void onChange(boolean selfChange, Uri uri) {
                            contactsGen.incrementAndGet();
                        }
                    });
        } catch (Throwable t) {
            contactsObserverRegistered.set(false);
        }
    }

    private static void ensureFilesObserver(ContentResolver resolver) {
        if (resolver == null || !filesObserverRegistered.compareAndSet(false, true)) {
            return;
        }
        try {
            Looper looper = Looper.getMainLooper();
            Handler handler = looper != null ? new Handler(looper) : null;
            resolver.registerContentObserver(
                    MediaStore.Files.getContentUri("external"),
                    true,
                    new ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            filesGen.incrementAndGet();
                        }

                        @Override
                        public void onChange(boolean selfChange, Uri uri) {
                            filesGen.incrementAndGet();
                        }
                    });
        } catch (Throwable t) {
            filesObserverRegistered.set(false);
        }
    }

    public static List<ContactEntry> getCjkContacts(ContentResolver resolver, boolean requirePhone) {
        if (resolver == null) return Collections.emptyList();
        ensureContactsObserver(resolver);
        long now = System.currentTimeMillis();
        ContactsSnapshot snap = contactsSnap;
        int curGen = contactsGen.get();
        if (snap != null && snap.requirePhone == requirePhone
                && snap.loadedGen == curGen && (now - snap.loadedAt) < CONTACTS_TTL_MS) {
            return snap.entries;
        }
        synchronized (CONTACTS_LOCK) {
            now = System.currentTimeMillis();
            int genBefore = contactsGen.get();
            snap = contactsSnap;
            if (snap != null && snap.requirePhone == requirePhone
                    && snap.loadedGen == genBefore && (now - snap.loadedAt) < CONTACTS_TTL_MS) {
                return snap.entries;
            }
            ArrayList<ContactEntry> list = new ArrayList<>();
            Cursor c = null;
            IN_INTERNAL_QUERY.set(Boolean.TRUE);
            try {
                c = resolver.query(
                        ContactsContract.Contacts.CONTENT_URI,
                        new String[]{"_id", "display_name", "photo_uri", "starred", "sort_key"},
                        requirePhone ? "has_phone_number = 1" : null,
                        null,
                        "starred DESC, sort_key ASC"
                );
                if (c != null) {
                    int colId = c.getColumnIndex("_id");
                    int colName = c.getColumnIndex("display_name");
                    int colPhoto = c.getColumnIndex("photo_uri");
                    int colStarred = c.getColumnIndex("starred");
                    int colSort = c.getColumnIndex("sort_key");
                    while (c.moveToNext()) {
                        String name = colName >= 0 ? c.getString(colName) : null;
                        if (name == null || name.isEmpty() || !PinyinDict.hasCjk(name)) {
                            continue;
                        }
                        String id = colId >= 0 ? c.getString(colId) : null;
                        if (id == null) continue;
                        long numId = -1L;
                        try {
                            numId = Long.parseLong(id);
                        } catch (NumberFormatException ignored) {}
                        String photo = colPhoto >= 0 ? c.getString(colPhoto) : null;
                        int starred = colStarred >= 0 ? c.getInt(colStarred) : 0;
                        String sortKey = colSort >= 0 ? c.getString(colSort) : "";
                        list.add(new ContactEntry(id, numId, name, photo, starred, sortKey));
                    }
                    List<ContactEntry> unmodifiable = Collections.unmodifiableList(list);
                    contactsSnap = new ContactsSnapshot(
                            unmodifiable, requirePhone, System.currentTimeMillis(), genBefore);
                    return unmodifiable;
                }
            } catch (SecurityException se) {
                return Collections.emptyList();
            } catch (Throwable t) {
                Log.w(TAG, "Contacts cache load failed: " + t.getMessage());
                return snap != null ? snap.entries : Collections.emptyList();
            } finally {
                IN_INTERNAL_QUERY.remove();
                if (c != null) {
                    try {
                        c.close();
                    } catch (Throwable ignored) {}
                }
            }
            return snap != null ? snap.entries : Collections.emptyList();
        }
    }

    public static List<FileEntry> getCjkFiles(Context context, ContentResolver resolver) {
        if (context != null && !hasStoragePermission(context)) {
            return Collections.emptyList();
        }
        ContentResolver cr = resolver != null ? resolver : (context != null ? context.getContentResolver() : null);
        if (cr == null) return Collections.emptyList();
        ensureFilesObserver(cr);
        long now = System.currentTimeMillis();
        FilesSnapshot snap = filesSnap;
        int curGen = filesGen.get();
        if (snap != null && snap.loadedGen == curGen && (now - snap.loadedAt) < FILES_TTL_MS) {
            return snap.entries;
        }
        synchronized (FILES_LOCK) {
            now = System.currentTimeMillis();
            int genBefore = filesGen.get();
            snap = filesSnap;
            if (snap != null && snap.loadedGen == genBefore && (now - snap.loadedAt) < FILES_TTL_MS) {
                return snap.entries;
            }
            ArrayList<FileEntry> list = new ArrayList<>();
            Cursor c = null;
            IN_INTERNAL_QUERY.set(Boolean.TRUE);
            try {
                c = cr.query(
                        MediaStore.Files.getContentUri("external"),
                        new String[]{"_id", "date_added", "_data", "media_type", "_display_name", "mime_type"},
                        null,
                        null,
                        "date_added DESC"
                );
                if (c != null) {
                    int colId = c.getColumnIndex("_id");
                    int colDate = c.getColumnIndex("date_added");
                    int colData = c.getColumnIndex("_data");
                    int colMediaType = c.getColumnIndex("media_type");
                    int colName = c.getColumnIndex("_display_name");
                    int colMime = c.getColumnIndex("mime_type");
                    while (c.moveToNext()) {
                        String name = colName >= 0 ? c.getString(colName) : null;
                        if (name == null || name.isEmpty() || !PinyinDict.hasCjk(name)) {
                            continue;
                        }
                        long id = colId >= 0 ? c.getLong(colId) : -1L;
                        long dateAdded = colDate >= 0 ? c.getLong(colDate) : 0L;
                        String path = colData >= 0 ? c.getString(colData) : null;
                        int mediaType = colMediaType >= 0 ? c.getInt(colMediaType) : 0;
                        String mime = colMime >= 0 ? c.getString(colMime) : null;
                        if (path == null) continue;
                        list.add(new FileEntry(id, name, mime, mediaType, path, dateAdded));
                    }
                    List<FileEntry> unmodifiable = Collections.unmodifiableList(list);
                    filesSnap = new FilesSnapshot(unmodifiable, System.currentTimeMillis(), genBefore);
                    return unmodifiable;
                }
            } catch (SecurityException se) {
                return Collections.emptyList();
            } catch (Throwable t) {
                Log.w(TAG, "MediaStore cache load failed: " + t.getMessage());
                return snap != null ? snap.entries : Collections.emptyList();
            } finally {
                IN_INTERNAL_QUERY.remove();
                if (c != null) {
                    try {
                        c.close();
                    } catch (Throwable ignored) {}
                }
            }
            return snap != null ? snap.entries : Collections.emptyList();
        }
    }
}
