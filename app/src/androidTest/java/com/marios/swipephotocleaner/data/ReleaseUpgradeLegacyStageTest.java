package com.marios.swipephotocleaner.data;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import static org.junit.Assert.*;

/**
 * Runs against the actual distributed v0.1.25 APK, not the candidate.
 * Deliberately Java + platform APIs only: no candidate Kotlin, coroutines,
 * Room, entities, generated ABI, or application classes may be loaded here.
 * The host verifies the compiled class dependencies before release signing.
 */
@RunWith(AndroidJUnit4.class)
public final class ReleaseUpgradeLegacyStageTest {
    private static final String ORIGIN = "Pictures/SwipePhotoCleanerUpgradeFixture/";
    private static final String DESTINATION = "Pictures/SwipePhotoCleanerUpgradeSorted/";
    private static final String PREFS = "spc_release_upgrade_fixture";
    private static final String TAG = "SPC_RELEASE_UPGRADE";

    @Test
    public void stageLegacyPairAndPendingPhoto() throws Exception {
        assertEquals("stage", InstrumentationRegistry.getArguments().getString("spc_release_upgrade"));
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.marios.swipephotocleaner", context.getPackageName());
        assertEquals(26L, context.getPackageManager().getPackageInfo(context.getPackageName(), 0).getLongVersionCode());
        SharedPreferences pref = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        assertFalse("Stage must run on a fresh disposable test install", pref.contains("uri"));
        File dbPath = context.getDatabasePath("swipe-photo-cleaner.db");
        assertTrue("Launched legacy app must create its actual Room database", dbPath.isFile());

        ContentResolver resolver = context.getContentResolver();
        long pairId;
        long journalId;
        Uri uri;
        String name;
        long modified;
        long size;
        long createdAt = System.currentTimeMillis();
        // Open without CREATE_IF_NECESSARY: a missing or wrong schema cannot
        // silently create a substitute database. Refuse nonempty user data.
        try (SQLiteDatabase legacy = SQLiteDatabase.openDatabase(dbPath.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            assertEquals(20, legacy.getVersion());
            legacy.beginTransaction();
            try {
                for (String table : new String[]{"folder_pairs", "pending_decisions",
                        "global_exclusions", "sort_progress", "keep_reviews", "batch_receipt", "operation_history",
                        "destination_aliases", "decision_events", "decision_predecessors",
                        "move_date_evidence", "duplicate_date_evidence", "repair_journal", "repair_operation_history"}) {
                    try (Cursor count = legacy.rawQuery("SELECT COUNT(*) FROM " + table, null)) {
                        assertTrue(count.moveToFirst());
                        assertEquals("Expected empty legacy table " + table, 0, count.getInt(0));
                    }
                }
                ContentValues media = new ContentValues();
                media.put(MediaStore.MediaColumns.DISPLAY_NAME, "spc_upgrade_fixture.jpg");
                media.put(MediaStore.MediaColumns.RELATIVE_PATH, ORIGIN);
                media.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
                media.put(MediaStore.MediaColumns.IS_PENDING, 1);
                uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), media);
                assertNotNull(uri);
                Bitmap bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
                try (OutputStream out = resolver.openOutputStream(uri, "w")) {
                    assertNotNull(out);
                    bitmap.eraseColor(Color.BLUE);
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out));
                } finally {
                    bitmap.recycle();
                }
                ContentValues publish = new ContentValues();
                publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
                assertEquals(1, resolver.update(uri, publish, null, null));
                String[] projection = {MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED};
                try (Cursor meta = resolver.query(uri, projection, null, null, null)) {
                    assertNotNull(meta);
                    assertTrue(meta.moveToFirst());
                    assertEquals(ORIGIN, meta.getString(0));
                    name = meta.getString(1);
                    size = meta.getLong(2);
                    modified = meta.getLong(3) * 1000L;
                    assertTrue(size > 0);
                    assertNotNull(name);
                }

                ContentValues pair = new ContentValues();
                pair.put("leftPath", ORIGIN);
                pair.put("rightPath", DESTINATION);
                pair.put("showLeftSource", 1);
                pair.put("showRightSource", 0);
                pair.put("createdAt", createdAt);
                pair.put("name", "Upgrade preserved pair");
                pair.put("sortOrder", 7L);
                pairId = legacy.insertOrThrow("folder_pairs", null, pair);
                assertTrue(pairId > 0);

                ContentValues pending = new ContentValues();
                pending.put("photoUri", uri.toString());
                pending.put("destinationPath", DESTINATION);
                pending.put("target", "folder");
                pending.put("originalPath", ORIGIN);
                pending.put("sourceVolume", MediaStore.VOLUME_EXTERNAL_PRIMARY);
                pending.put("originalName", name);
                pending.put("modifiedMs", modified);
                pending.put("sourceSize", size);
                pending.put("operationState", "pending");
                pending.put("queuedAt", createdAt);
                legacy.insertOrThrow("pending_decisions", null, pending);

                // An actual schema-20 unbatched historical journal row must survive
                // the in-place update without becoming an actionable decision.
                ContentValues journal = new ContentValues();
                journal.put("photoUri", uri.toString());
                journal.put("identity", "legacy-upgrade-journal");
                journal.put("action", "folder");
                journal.put("modeKey", "pair:" + pairId);
                journal.put("createdAt", createdAt);
                journal.put("state", "undone");
                journalId = legacy.insertOrThrow("decision_events", null, journal);
                assertTrue(journalId > 0);

                ContentValues exclusion = new ContentValues();
                exclusion.put("path", "Pictures/UpgradeExcluded/");
                legacy.insertOrThrow("global_exclusions", null, exclusion);
                ContentValues exception = new ContentValues();
                exception.put("path", "Pictures/UpgradeExcluded/Included/");
                exception.put("excluded", 0);
                legacy.insertOrThrow("global_exclusions", null, exception);
                ContentValues receipt = new ContentValues();
                receipt.put("id", 1);
                receipt.put("batchId", "upgrade-fixture-receipt");
                receipt.put("isTrash", 0);
                receipt.put("total", 2);
                receipt.put("processed", 2);
                receipt.put("verified", 1);
                receipt.put("status", "completed");
                receipt.put("updatedAt", createdAt);
                legacy.insertOrThrow("batch_receipt", null, receipt);
                // v0.1.25 writes both receipt stores; unlike the old
                // schema-7 fixture no migration will backfill this history.
                receipt.remove("id");
                receipt.put("destinationPath", DESTINATION);
                legacy.insertOrThrow("operation_history", null, receipt);

                // Schema 20 already contains presentation-only repair history.
                // Stage a synthetic denied attempt, not a provider mutation or
                // an actionable repair journal. It must survive unchanged.
                ContentValues repairHistory = new ContentValues();
                repairHistory.put("operationId", "batch:upgrade-fixture-repair:0");
                repairHistory.put("batchId", "upgrade-fixture-repair");
                repairHistory.put("position", 0);
                repairHistory.put("kind", "BURST");
                repairHistory.put("photoUri", uri.toString());
                repairHistory.put("name", name);
                repairHistory.put("folder", ORIGIN);
                repairHistory.put("targetName", "spc_upgrade_not_attempted.jpg");
                repairHistory.put("phase", "FINAL");
                repairHistory.put("outcome", "NOT_ATTEMPTED");
                repairHistory.put("createdAtMs", createdAt);
                repairHistory.put("updatedAtMs", createdAt);
                legacy.insertOrThrow("repair_operation_history", null, repairHistory);

                ContentValues cursor = new ContentValues();
                cursor.put("modeKey", "pair:" + pairId);
                cursor.put("anchorCaptureMs", 123L);
                cursor.put("anchorId", 7L);
                cursor.put("anchorVolume", MediaStore.VOLUME_EXTERNAL_PRIMARY);
                legacy.insertOrThrow("sort_progress", null, cursor);

                legacy.setTransactionSuccessful();
            } finally {
                legacy.endTransaction();
            }
        }
        // Stage a synthetic fingerprint in the exact prior disposable
        // cache schema. If the baseline opened its own cache, use that real
        // database; otherwise create the schema-4 fixture without Room ABI.
        // This is separate from the real legacy organizer database above.
        File cachePath = context.getDatabasePath("similarity-cache.db");
        boolean cacheExisted = cachePath.isFile();
        try (SQLiteDatabase cache = SQLiteDatabase.openOrCreateDatabase(cachePath, null)) {
            if (!cacheExisted) {
                cache.execSQL("CREATE TABLE fingerprints (`key` TEXT NOT NULL PRIMARY KEY, sha256 TEXT, " +
                        "hash INTEGER, red INTEGER NOT NULL, green INTEGER NOT NULL, blue INTEGER NOT NULL, " +
                        "aspect REAL NOT NULL, textured INTEGER NOT NULL, vector BLOB, touched INTEGER NOT NULL, " +
                        "sourcePixels INTEGER NOT NULL DEFAULT 0, sharpness REAL NOT NULL DEFAULT 0, " +
                        "exposure REAL NOT NULL DEFAULT 0, centerHash INTEGER, centerChecked INTEGER NOT NULL DEFAULT 0)");
                cache.execSQL("CREATE TABLE original_digests (`key` TEXT NOT NULL PRIMARY KEY, sha256 TEXT NOT NULL, touched INTEGER NOT NULL)");
                cache.setVersion(4);
            }
            assertEquals(4, cache.getVersion());
            ContentValues fingerprint = new ContentValues();
            fingerprint.put("key", "release-upgrade-cache-sentinel");
            fingerprint.put("hash", 123L);
            fingerprint.put("red", 5);
            fingerprint.put("green", 6);
            fingerprint.put("blue", 7);
            fingerprint.put("aspect", 1.0);
            fingerprint.put("textured", 1);
            fingerprint.put("touched", createdAt);
            fingerprint.put("sourcePixels", 2304L);
            fingerprint.put("centerChecked", 1);
            cache.insertOrThrow("fingerprints", null, fingerprint);
            ContentValues digest = new ContentValues();
            digest.put("key", "release-upgrade-cache-sentinel");
            digest.put("sha256", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
            digest.put("touched", createdAt);
            cache.insertOrThrow("original_digests", null, digest);
        }
        assertTrue(pref.edit().putString("uri", uri.toString()).putString("hash", hash(resolver, uri))
                .putLong("pairId", pairId).putLong("journalId", journalId).putString("name", name)
                .putLong("size", size).putLong("modified", modified).putLong("createdAt", createdAt).commit());
        Log.i(TAG, "RELEASE_UPGRADE_STAGE_PASS version=26 schema=20 fixture=committed");
    }

    private static String hash(ContentResolver resolver, Uri uri) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = resolver.openInputStream(uri)) {
            assertNotNull(in);
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        StringBuilder result = new StringBuilder(64);
        for (byte b : digest.digest()) {
            result.append(Character.forDigit((b & 0xff) >>> 4, 16));
            result.append(Character.forDigit(b & 0xf, 16));
        }
        return result.toString();
    }
}
