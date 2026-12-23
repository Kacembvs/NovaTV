package com.nova.iptv.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nova.iptv.data.db.ContentEntity
import com.nova.iptv.data.db.NovaDatabase
import com.nova.iptv.data.db.ProfileEntity
import com.nova.iptv.domain.ContentKind
import com.nova.iptv.domain.ProfileType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CatalogueWriterTest {
    private lateinit var db: NovaDatabase

    @Before
    fun open() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), NovaDatabase::class.java)
            .allowMainThreadQueries().build()
        db.profileDao().insert(ProfileEntity(id = 1, name = "Test", type = ProfileType.M3U, url = "http://example.com"))
        Unit
    }

    @After
    fun close() = db.close()

    private fun item(ref: String, index: Int, kind: ContentKind = ContentKind.MOVIE, name: String = ref, logo: String? = null, tvgId: String? = null) =
        ContentEntity(profileId = 1, kind = kind, name = name, groupTitle = "G", logo = logo, streamRef = ref, tvgId = tvgId, sortIndex = index)

    private suspend fun sync(vararg items: ContentEntity): Int {
        val writer = CatalogueWriter(db, 1)
        writer.open()
        items.forEach { writer.add(it) }
        return writer.finish()
    }

    private suspend fun rows() = db.contentDao().pageById(1, 0, 10_000)

    @Test
    fun unchangedCatalogueKeepsTheSameRows() = runBlocking {
        val items = Array(1_200) { item("movie/$it.mp4", it) }
        assertEquals(1_200, sync(*items))
        val before = rows()
        assertEquals(1_200, sync(*items))
        assertEquals(before, rows())
    }

    @Test
    fun onlyDifferencesAreApplied() = runBlocking {
        sync(item("a", 0), item("b", 1), item("c", 2))
        val ids = rows().associate { it.streamRef to it.id }
        assertEquals(3, sync(item("new", 0), item("a", 1), item("c", 2, logo = "http://logo")))
        val rows = rows().associateBy { it.streamRef }
        assertEquals(setOf("new", "a", "c"), rows.keys)
        assertEquals(ids["a"], rows.getValue("a").id)
        assertEquals(1, rows.getValue("a").sortIndex)
        assertEquals(ids["c"], rows.getValue("c").id)
        assertEquals("http://logo", rows.getValue("c").logo)
    }

    @Test
    fun interruptedDownloadKeepsTheSavedCatalogue() = runBlocking {
        sync(item("a", 0), item("b", 1))
        val writer = CatalogueWriter(db, 1)
        writer.open()
        writer.add(item("a", 0))
        // finish() is never reached.
        assertEquals(listOf("a", "b"), rows().map { it.streamRef })
    }

    @Test
    fun emptySectionKeepsSavedItemsAndExactDuplicatesAreStoredOnce() = runBlocking {
        sync(item("live", 0, ContentKind.LIVE), item("film", 1))
        assertEquals(2, sync(item("live", 0, ContentKind.LIVE), item("live", 1, ContentKind.LIVE)))
        assertEquals(setOf("live", "film"), rows().map { it.streamRef }.toSet())
    }

    @Test
    fun guideIdFoundByNameSurvivesAnUpdate() = runBlocking {
        sync(item("live", 0, ContentKind.LIVE))
        db.contentDao().setTvgId(rows().single().id, "tf1.fr")
        sync(item("live", 0, ContentKind.LIVE, logo = "http://logo"))
        assertEquals("tf1.fr", rows().single().tvgId)
        assertEquals("http://logo", rows().single().logo)
    }
}
