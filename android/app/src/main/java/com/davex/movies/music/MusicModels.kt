package com.davex.movies.music

/** Where a track comes from — decides its stream/download URL shape. */
enum class MusicSource { NATIVE, YTM }

data class MusicTrack(
    val id: String,
    val title: String,
    val artist: String,
    val durationSeconds: Int? = null,
    val thumbnail: String? = null,
    val source: MusicSource = MusicSource.YTM,
) {
    val durationLabel: String?
        get() = durationSeconds?.let { total ->
            "%d:%02d".format(total / 60, total % 60)
        }
}

/** One YTM home shelf entry: playable song, or an album/playlist/artist/mood tile. */
data class YtmShelfItem(
    val kind: String,
    val id: String,
    val title: String,
    val subtitle: String?,
    val thumbnail: String?,
    val durationSeconds: Int? = null,
)

data class YtmShelf(
    val title: String,
    val kind: String?,
    val items: List<YtmShelfItem>,
)

/** Music home category chips, mirroring the website's Music page. */
data class MusicCategory(val label: String, val query: String?)

val MUSIC_CATEGORIES: List<MusicCategory> = listOf(
    MusicCategory("Trending", null),
    MusicCategory("Hip-Hop", "hip hop music"),
    MusicCategory("Afrobeats", "afrobeats"),
    MusicCategory("R&B", "rnb soul music"),
    MusicCategory("Pop", "pop music hits"),
    MusicCategory("Amapiano", "amapiano"),
    MusicCategory("Gospel", "gospel music"),
    MusicCategory("Reggae", "reggae music"),
    MusicCategory("Latin", "latin music"),
    MusicCategory("Rhumba", "rhumba music"),
    MusicCategory("Bongo Flava", "bongo flava"),
    MusicCategory("Gengetone", "gengetone"),
    MusicCategory("WWE Themes", "wwe theme songs entrance music"),
)
