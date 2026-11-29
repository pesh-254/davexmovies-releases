package com.davex.movies.music

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieBoxMusicMapperTest {

    @Test
    fun mapsOfficialSectionsAndMovieSubjectFields() {
        val root = Json.parseToJsonElement(
            """{"code":200,"data":{"sections":[{"title":"Music Videos","items":[{"id":"s1","name":"Song One","poster":"https://img/1.jpg","duration":"3:42","genres":["Afrobeats"]}]}]}}"""
        ).jsonObject

        val shelves = MovieBoxMusicMapper.home(root)

        assertEquals(1, shelves.size)
        assertEquals("Music Videos", shelves.single().title)
        assertEquals("s1", shelves.single().tracks.single().id)
        assertEquals("Song One", shelves.single().tracks.single().title)
        assertEquals(222, shelves.single().tracks.single().durationSeconds)
        assertEquals("Afrobeats", shelves.single().tracks.single().artist)
    }

    @Test
    fun mapsFlatCategoryListAndSubjectIdAlias() {
        val root = Json.parseToJsonElement(
            """{"data":{"list":[{"subjectId":"s2","title":"Song Two","cover":"https://img/2.jpg"}]}}"""
        ).jsonObject

        val tracks = MovieBoxMusicMapper.home(root).single().tracks

        assertEquals("s2", tracks.single().id)
        assertEquals("https://img/2.jpg", tracks.single().thumbnail)
    }

    @Test
    fun mapsSearchItemsAndDropsRowsWithoutRequiredIdentity() {
        val root = Json.parseToJsonElement(
            """{"data":{"items":[{"id":"s3","name":"Song Three"},{"name":"Missing ID"},{"id":"s4"}]}}"""
        ).jsonObject

        val tracks = MovieBoxMusicMapper.search(root)

        assertEquals(listOf("s3"), tracks.map { it.id })
        assertTrue(tracks.all { it.source == MusicSource.NATIVE })
    }
}
