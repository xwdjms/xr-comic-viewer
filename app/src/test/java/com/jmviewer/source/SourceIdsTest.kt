package com.jmviewer.source

import com.jmviewer.data.FavoriteEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceIdsTest {
    @Test
    fun noDefaultOrLegacySourceIdIsAccepted() {
        assertNull(SourceIds.decodeAlbum("422123"))
        assertTrue(SourceIds.encodeAlbum("xr_demo", "422123").startsWith("xra1:"))
    }

    @Test
    fun importedSourceIdsAreNamespacedAndRoundTrip() {
        val album = SourceIds.encodeAlbum("xr_demo", "id:with/weird?chars")
        assertTrue(album.startsWith("xra1:"))
        assertEquals("xr_demo" to "id:with/weird?chars", SourceIds.decodeAlbum(album))

        val chapter = SourceIds.encodeChapter(album, "ep\"" + "\u0001")
        val decoded = SourceIds.decodeChapter(chapter)
        assertEquals(album, decoded?.first)
        assertEquals("ep\"" + "\u0001", decoded?.second)
        assertNotEquals(album, SourceIds.encodeAlbum("other_source", "id:with/weird?chars"))
    }

    @Test
    fun localFavoriteSerializesHeadersAndSource() {
        val entry = FavoriteEntry(
            sourceKey = "xr_demo",
            albumId = "xra1:abc",
            name = "演示漫画",
            cover = "http://example.test/cover.png",
            coverHeaders = mapOf("Referer" to "http://example.test/"),
            tags = listOf("本地"),
        )
        val json = Json { encodeDefaults = true }
        val restored = json.decodeFromString<FavoriteEntry>(json.encodeToString(entry))
        assertEquals(entry, restored)
    }
}
