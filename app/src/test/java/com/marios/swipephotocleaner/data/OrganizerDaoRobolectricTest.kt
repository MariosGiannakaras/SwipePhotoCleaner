package com.marios.swipephotocleaner.data

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Room tests run under a JVM Android shadow; real MediaStore/emulator flows remain M06. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OrganizerDaoRobolectricTest {
    private lateinit var db: AppDatabase
    private val dao: OrganizerDao get() = db.dao()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(), AppDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After fun tearDown() {
        db.close()
    }

    private fun pending(uri: String) = PendingDecision(
        photoUri = uri,
        target = "folder",
        destinationPath = "Pictures/Sorted/",
        originalPath = "DCIM/Camera/",
        sourceVolume = "external_primary",
        originalName = "synthetic.jpg",
        captureMs = 1720000000000L,
        modifiedMs = 1720000000000L
    )

    @Test fun queuedPhotoAndCursorCommitTogetherAndDuplicateCannotOverwrite() = runBlocking {
        val item = pending("content://media/external/images/media/1")
        val first = SortProgress("pair:1", 200L, 2L)
        assertTrue(dao.queueAndAdvance(item, first))
        assertEquals(item, dao.pendingFor(item.photoUri))
        assertEquals(first, dao.progressFor(first.modeKey))
        assertFalse(dao.queueAndAdvance(
            item.copy(destinationPath = "Pictures/Elsewhere/"), SortProgress("pair:1", 100L, 1L)
        ))
        assertEquals(item, dao.pendingFor(item.photoUri))
        assertEquals(first, dao.progressFor(first.modeKey))
    }

    @Test fun inFlightUndoNeverRemovesDecisionOrChangesCursor() = runBlocking {
        val item = pending("content://media/external/images/media/2")
        val cursor = SortProgress("pair:1", 200L, 2L)
        assertTrue(dao.queueAndAdvance(item, cursor))
        dao.savePending(item.copy(operationState = "in_flight", expectedSha256 = "test"))
        assertFalse(dao.undoAndRestore(item.photoUri, false, SortProgress("pair:1", 300L, 3L)))
        assertEquals("in_flight", dao.pendingFor(item.photoUri)?.operationState)
        assertEquals(cursor, dao.progressFor("pair:1"))
    }

    @Test fun pendingUndoIsAtomicAndCannotRepeat() = runBlocking {
        val item = pending("content://media/external/images/media/3")
        assertTrue(dao.queueAndAdvance(item, SortProgress("pair:1", 100L, 1L)))
        val restored = SortProgress("pair:1", 300L, 3L)
        assertTrue(dao.undoAndRestore(item.photoUri, false, restored))
        assertNull(dao.pendingFor(item.photoUri))
        assertEquals(restored, dao.progressFor("pair:1"))
        assertFalse(dao.undoAndRestore(item.photoUri, false, SortProgress("pair:1", 500L, 5L)))
        assertEquals(restored, dao.progressFor("pair:1"))
    }

    @Test fun keepIsIdempotentAndMissingKeepCannotMoveCursor() = runBlocking {
        val review = KeepReview("content://media/external/images/media/4")
        val keptCursor = SortProgress("keep-trash", 200L, 2L)
        assertTrue(dao.keepAndAdvance(review, keptCursor))
        assertFalse(dao.keepAndAdvance(review, SortProgress("keep-trash", 100L, 1L)))
        assertEquals(keptCursor, dao.progressFor("keep-trash"))

        val originalCursor = SortProgress("keep-trash", 300L, 3L)
        assertTrue(dao.undoAndRestore(review.photoUri, true, originalCursor))
        assertNull(dao.keptFor(review.photoUri))
        assertEquals(originalCursor, dao.progressFor("keep-trash"))
        assertFalse(dao.undoAndRestore(review.photoUri, true, SortProgress("keep-trash", 500L, 5L)))
        assertEquals(originalCursor, dao.progressFor("keep-trash"))
    }

    @Test fun globalQueueCannotDuplicateAcrossDifferentFolderPairs() = runBlocking {
        val item = pending("content://media/external/images/media/5")
        assertTrue(dao.queueAndAdvance(item, SortProgress("pair:1", 300L, 3L)))
        assertFalse(dao.queueAndAdvance(item.copy(destinationPath = "Pictures/Second/"),
            SortProgress("pair:2", 200L, 2L)))
        assertEquals("Pictures/Sorted/", dao.pendingFor(item.photoUri)?.destinationPath)
        assertNull(dao.progressFor("pair:2"))
    }

    @Test fun queuedDecisionSurvivesClosingAndReopeningDiskDatabase() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val name = "restart-queue-test.db"
        context.deleteDatabase(name)
        try {
            val first = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .allowMainThreadQueries().build()
            val item = pending("content://media/external/images/media/6")
            val cursor = SortProgress("pair:9", 123L, 9L)
            try {
                assertTrue(first.dao().queueAndAdvance(item, cursor))
            } finally {
                first.close()
            }
            val reopened = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .allowMainThreadQueries().build()
            try {
                assertEquals(item, reopened.dao().pendingFor(item.photoUri))
                assertEquals(cursor, reopened.dao().progressFor("pair:9"))
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
