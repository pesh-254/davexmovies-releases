package com.davex.movies.data.remote

import com.davex.movies.data.model.TitleItem
import com.davex.movies.data.model.formatDurationLabel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Tolerant readers for the endpoints whose payloads are passthrough-shaped
 * (section families, site /api sports+WWE, captions, YTM collections).
 * The site does the same normalisation in TypeScript; this is the port.
 */
fun JsonObject.str(vararg keys: String): String? {
    for (key in keys) {
        val value = this[key]
        if (value is JsonPrimitive && value.contentOrNull?.isNotBlank() == true) {
            return value.contentOrNull
        }
    }
    return null
}

fun JsonObject.intOrNull(vararg keys: String): Int? {
    for (key in keys) {
        val value = this[key] as? JsonPrimitive ?: continue
        value.intOrNull?.let { return it }
        value.contentOrNull?.toIntOrNull()?.let { return it }
    }
    return null
}

fun JsonObject.strList(vararg keys: String): List<String> {
    for (key in keys) {
        when (val value = this[key]) {
            is JsonArray -> return value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .filter { it.isNotBlank() }
            is JsonPrimitive -> value.contentOrNull?.let {
                return it.split(",").map { part -> part.trim() }.filter { part -> part.isNotBlank() }
            }
            else -> Unit
        }
    }
    return emptyList()
}

fun JsonElement?.asObject(): JsonObject? = this as? JsonObject

fun JsonObject.arrayAt(vararg keys: String): List<JsonObject> {
    for (key in keys) {
        val value = this[key]
        if (value is JsonArray) {
            return value.mapNotNull { element ->
                val obj = element as? JsonObject
                // Some feeds wrap the real card in a "subject" object.
                if (obj == null) null else obj["subject"]?.asObject() ?: obj
            }
        }
    }
    return emptyList()
}

/** Map one subject-shaped JSON object onto the shared card model. */
fun JsonObject.toTitleItem(): TitleItem? {
    val id = str("subject_id", "subjectId", "id") ?: return null
    val title = str("title", "name") ?: return null
    val coverUrl = str("poster_url", "posterUrl", "poster", "image", "thumbnail", "cover")
        ?: ((this["cover"] as? JsonObject)?.str("url", "path", "src"))
        ?: ((this["image"] as? JsonObject)?.str("url", "path", "src"))
    return TitleItem(
        id = id,
        title = title,
        posterUrl = coverUrl,
        year = str("year") ?: str("release_date", "releaseDate")?.take(4),
        subjectType = intOrNull("subject_type", "subjectType", "type"),
        rating = str("imdb_rating", "imdbRating", "rating"),
        durationLabel = str("duration_label", "durationLabel")?.takeIf { it.isNotBlank() }
            ?: str("duration")?.let(::formatDurationLabel),
        genres = strList("genre", "genres"),
    )
}
