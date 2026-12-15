package nu.fourz.plinket

import kotlinx.serialization.Serializable
import java.time.Instant
import java.text.Normalizer

internal sealed interface Favorite

@Serializable
internal data class Album(
    val id: String, val name: String, val artist: String = "", val year: Int? = null,
    val cover: String? = null, val artistId: String? = null, val genres: List<String> = emptyList(),
    val moods: List<String> = emptyList(), val rating: Int? = null, val created: Long? = null,
    val played: Long? = null, val sortName: String? = null,
) : Favorite

@Serializable
internal data class Song(
    val id: String, val title: String, val artist: String, val seconds: Int,
    val album: String = "", val albumId: String? = null, val artistId: String? = null,
    val cover: String? = null, val disc: Int = 1, val track: Int? = null,
) : Favorite

@Serializable internal data class Artist(
    val id: String, val name: String, val cover: String?, val albums: Int?, val sortName: String? = null,
) : Favorite {
    val sortKey get() = sortName?.takeIf { it.isNotBlank() } ?: name
    val letter get() = Normalizer.normalize(sortKey.trim(), Normalizer.Form.NFD)
        .firstOrNull()?.takeIf(Char::isLetter)?.uppercase() ?: "#"
}
@Serializable internal data class Playlist(val id: String, val name: String, val cover: String?, val comment: String, val count: Int, val seconds: Int)
@Serializable internal data class MusicList(
    val artists: List<Artist> = emptyList(), val albums: List<Album> = emptyList(), val songs: List<Song> = emptyList(),
) {
    val empty get() = artists.isEmpty() && albums.isEmpty() && songs.isEmpty()
}

@Serializable internal data class Catalog(
    val albums: List<Album> = emptyList(), val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(), val favorites: MusicList = MusicList(),
)

internal enum class Sort(val label: String, val ascending: Boolean = false) {
    Added("Recently added"), Played("Recently played"), Rating("Rating"), Title("Title", true), Artist("Artist", true), Year("Year")
}

internal data class AlbumFilter(
    val genre: String? = null, val mood: String? = null, val favorites: Boolean = false, val minimum: Int = 0,
) {
    fun matches(album: Album, starred: Set<String>) =
        (!favorites || album.id in starred) && (album.rating ?: 0) >= minimum &&
            (genre == null || album.genres.any { it.equals(genre, true) }) &&
            (mood == null || album.moods.any { it.equals(mood, true) })
}

internal fun List<Album>.ordered(sort: Sort, ascending: Boolean): List<Album> {
    fun <T : Comparable<T>> byKey(selector: (Album) -> T?) =
        compareBy(nullsLast(if (ascending) naturalOrder<T>() else reverseOrder<T>()), selector)
    val comparator = when (sort) {
        Sort.Added -> byKey { it.created }
        Sort.Played -> byKey { it.played }
        Sort.Title -> byKey { (it.sortName?.takeIf(String::isNotBlank) ?: it.name).lowercase() }
        Sort.Rating -> byKey { it.rating?.takeIf { rating -> rating > 0 } }
        Sort.Artist -> byKey { it.artist.lowercase().ifBlank { null } }.thenBy(nullsLast()) { it.year }
        Sort.Year -> byKey { it.year }
    }
    return sortedWith(comparator.thenBy { (it.sortName?.takeIf(String::isNotBlank) ?: it.name).lowercase() })
}

internal fun String?.timestamp() = this?.let {
    try { Instant.parse(it).toEpochMilli() } catch (_: java.time.format.DateTimeParseException) { null }
}
