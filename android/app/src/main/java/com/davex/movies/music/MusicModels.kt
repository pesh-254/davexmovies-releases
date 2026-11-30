package com.davex.movies.music

/** Origin tag used by the shared music playback controller. */
enum class MusicSource { NATIVE, YTM }

data class MusicTrack(
    val id: String,
    val title: String,
    val artist: String,
    val durationSeconds: Int? = null,
    val thumbnail: String? = null,
    val source: MusicSource = MusicSource.YTM,
    /** Non-null for shelf entries that open a collection instead of
     * playing: "album", "playlist" or "artist". */
    val collection: String? = null,
) {
    val durationLabel: String?
        get() = durationSeconds?.let { total ->
            "%d:%02d".format(total / 60, total % 60)
        }
}

/** Quick-search chips that submit YouTube Music search terms. */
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
