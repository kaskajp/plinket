package nu.fourz.plinket

import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    @Test fun combinesTagsRatingAndFavorites() {
        val album = Album("1", "Record", genres = listOf("Alternative", "Rock"), moods = listOf("Calm"), rating = 4)
        val filter = AlbumFilter("rock", "calm", favorites = true, minimum = 4)
        val starred = setOf(album.id)
        assertTrue(filter.matches(album, starred))
        assertFalse(filter.matches(album.copy(rating = 3), starred))
        assertFalse(filter.matches(album.copy(moods = emptyList()), starred))
        assertFalse(filter.matches(album.copy(genres = listOf("Pop")), starred))
        assertFalse(filter.matches(album, emptySet()))
    }

    @Test fun sortsArtistAlbumsChronologicallyWithMissingValuesLast() {
        val newer = Album("1", "A", artist = "Y", year = 2020)
        val older = Album("2", "B", artist = "Y", year = 1985)
        val missing = Album("3", "C")
        val first = Album("4", "D", artist = "A")
        val items = listOf(missing, newer, older, first)
        assertEquals(listOf(older, newer, first, missing), items.ordered(Sort.Artist, false))
        assertEquals(listOf(first, older, newer, missing), items.ordered(Sort.Artist, true))
    }

    @Test fun keepsUnplayedAlbumsAtTheEndInBothDirections() {
        val recent = Album("one", "New", played = 100L)
        val old = Album("two", "Old", played = 50L)
        val never = Album("three", "A")
        val albums = listOf(never, old, recent)
        assertEquals(listOf(recent, old, never), albums.ordered(Sort.Played, false))
        assertEquals(listOf(old, recent, never), albums.ordered(Sort.Played, true))
    }

    @Test fun scrobblingRequiresRealListeningForLongEnough() {
        assertFalse(countsAsPlay(30, 30000))
        assertFalse(countsAsPlay(61, 30499))
        assertTrue(countsAsPlay(61, 30500))
        assertTrue(countsAsPlay(1200, 240000))
        assertFalse(countsAsPlay(0, 239999))
        assertTrue(countsAsPlay(0, 240000))
    }
}
