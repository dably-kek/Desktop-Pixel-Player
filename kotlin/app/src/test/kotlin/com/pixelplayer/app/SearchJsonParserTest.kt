package com.pixelplayer.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SearchJsonParserTest {

    @Test
    fun `parses valid core search json`() {
        val tracks = SearchJsonParser.parseTracks(
            """
            [
              {"id": 10, "title": "A", "artist": "B", "duration": 61000, "artwork": "https://img", "permalink": "https://p"},
              {"id": 11, "title": "", "artist": "", "duration": 0, "artwork": "", "permalink": ""}
            ]
            """.trimIndent()
        )

        assertEquals(2, tracks.size)
        assertEquals(10L, tracks[0].id)
        assertEquals("A", tracks[0].title)
        assertEquals("B", tracks[0].artist)
        assertEquals(61_000L, tracks[0].durationMs)
        assertEquals("1:01", tracks[0].durationLabel)
        assertEquals(TrackSource.REMOTE, tracks[0].source)
        assertEquals("Без названия", tracks[1].title)
    }

    @Test
    fun `skips malformed items and tolerates unknown fields`() {
        val tracks = SearchJsonParser.parseTracks(
            """[{"id": 1, "title": "Ok", "artist": "X", "duration": 1000, "extra": {"nested": true}}, {"title": "no id"}]"""
        )
        assertEquals(1, tracks.size)
        assertEquals(1L, tracks.single().id)
    }

    @Test
    fun `empty or null json returns empty list`() {
        assertTrue(SearchJsonParser.parseTracks("").isEmpty())
        assertTrue(SearchJsonParser.parseTracks("null").isEmpty())
        assertTrue(SearchJsonParser.parseTracks("[]").isEmpty())
    }

    @Test
    fun `invalid json throws`() {
        assertFailsWith<IllegalArgumentException> {
            SearchJsonParser.parseTracks("{oops")
        }
    }
}
