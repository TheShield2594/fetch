package com.fetch.tv.data.backup

import com.fetch.tv.data.history.CaughtUpShow
import com.fetch.tv.data.history.FinishedTitle
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.website.device.DeviceAddon
import com.fetch.tv.data.website.device.DeviceProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvBackupFormatTest {

    private fun entry(
        id: String,
        videoId: String = id,
        position: Long = 1_000_000,
        duration: Long = 6_000_000,
        at: Long = 100,
        season: Int? = null,
        episode: Int? = null,
        upNext: Boolean = false,
        source: String? = null
    ) = ProgressEntry(
        contentId = id, contentType = if (season == null) "movie" else "series", name = "Title $id",
        videoId = videoId, season = season, episode = episode, positionMs = position, durationMs = duration,
        lastWatched = at, upNext = upNext, source = source
    )

    /** A backup as the Android TV's TvBackup and ProfileTransfer write it (Gson leaves nulls out). */
    private val androidBackup = Json.parseToJsonElement(
        """
        {"format":"fetch-backup","version":2,"exportedAt":1700000000000,"includesAddons":true,
         "profiles":[
          {"format":"fetch-profile","version":2,"exportedAt":1700000000000,
           "profile":{"name":"Profile 1","avatarColorHex":"#E53935","avatarId":"fox"},
           "settings":{"layout_settings":{"hero_enabled":false}},
           "library":[{"id":"tt1","type":"movie","name":"Lib","posterShape":"poster"}],
           "watched":[
             {"contentId":"tt0944947","contentType":"series","title":"Thrones","season":1,"episode":1,"watchedAt":50},
             {"contentId":"tt0133093","contentType":"movie","title":"The Matrix","watchedAt":90}
           ],
           "progress":{
             "tt0944947_s1e2":{"contentId":"tt0944947","contentType":"series","name":"Thrones","videoId":"tt0944947:1:2","season":1,"episode":2,"position":600000,"duration":3000000,"lastWatched":70,"source":"local","excludedNextUpSeasons":[]},
             "tt0944947_s1e3":{"contentId":"tt0944947","contentType":"series","name":"Thrones","videoId":"tt0944947:1:3","season":1,"episode":3,"position":900000,"duration":3000000,"lastWatched":80,"source":"local"},
             "tt7":{"contentId":"tt7","contentType":"movie","name":"Done","videoId":"tt7","position":5900000,"duration":6000000,"lastWatched":85},
             "tt8":{"contentId":"tt8","contentType":"movie","name":"From Trakt","videoId":"tt8","position":0,"duration":0,"progressPercent":40.0,"lastWatched":86,"source":"trakt_playback"}
           },
           "homeLayout":{"home_catalog_order_keys":"[]"},
           "primary":true,
           "addons":{"urls":["https://a.example/manifest.json","https://b.example/manifest.json"],
                     "enabled":{"https://b.example/manifest.json":false},
                     "names":{"https://a.example/manifest.json":"A"}}},
          {"format":"fetch-profile","version":2,"profile":{"name":"Kids"},"primary":false,"usesPrimaryAddons":true,"hadPin":true,
           "parental":{"isKidsProfile":true,"maxLevel":"OLDER_KIDS","allowUnrated":false}},
          {"format":"something-else"}
         ],
         "leftOut":[]}
        """.trimIndent()
    ).jsonObject

    @Test
    fun `an Android TV backup reads with its profiles and addons`() {
        val contents = TvBackupFormat.read(androidBackup)
        assertEquals(1, contents.unreadable)
        assertTrue(contents.includesAddons)
        val (main, kids) = contents.profiles
        assertEquals("Profile 1", main.name)
        assertTrue(main.isPrimary)
        assertEquals("#E53935", main.avatarColorHex)
        assertEquals("fox", main.avatarId)
        assertEquals(buildJsonObject { put("layout_settings", buildJsonObject { put("hero_enabled", false) }) }, main.settings)
        assertEquals(
            listOf(DeviceAddon("https://a.example/manifest.json", true, "A"), DeviceAddon("https://b.example/manifest.json", false, null)),
            main.addons
        )
        assertEquals("Kids", kids.name)
        assertTrue(kids.hadPin)
        assertEquals(true, kids.usesPrimaryAddons)
        assertNull(kids.addons)
    }

    @Test
    fun `Android TV progress becomes one resume point per title without finished or tracker ones`() {
        val progress = TvBackupFormat.read(androidBackup).profiles.first().progress
        // Thrones's latest episode only; the 98% movie is finished; Trakt's point comes back from Trakt.
        assertEquals(listOf("tt0944947:1:3"), progress.entries.map { it.videoId })
        assertEquals(900_000L, progress.entries.single().positionMs)
        assertEquals(listOf("tt0944947:1:1", "tt0133093"), progress.watched)
        assertEquals(listOf("tt0133093", "tt0944947"), progress.finished.map { it.contentId })
    }

    @Test
    fun `a backup that isn't one or is too new is refused with a message`() {
        assertEquals(TvBackupFormat.NOT_A_BACKUP, assertFailsWith<IllegalArgumentException> {
            TvBackupFormat.read(buildJsonObject { put("format", "fetch-profile") })
        }.message)
        assertEquals(TvBackupFormat.TOO_NEW, assertFailsWith<IllegalArgumentException> {
            TvBackupFormat.read(buildJsonObject { put("format", "fetch-backup"); put("version", 3) })
        }.message)
        assertEquals(TvBackupFormat.NO_PROFILES, assertFailsWith<IllegalArgumentException> {
            TvBackupFormat.read(buildJsonObject { put("format", "fetch-backup"); put("version", 2) })
        }.message)
    }

    @Test
    fun `the backup written is the Android TV's shape`() {
        val progress = ProgressFile(
            entries = listOf(
                entry("tt1", "tt1:2:3", season = 2, episode = 3, at = 40),
                entry("tt2", at = 30),
                entry("tt3", "tt3:1:1", position = 0, duration = 0, season = 1, episode = 1, upNext = true),
                entry("tt4", source = "trakt")
            ),
            watched = listOf("tt1:2:2", "tt9", "kitsu:5:7", "tt5"),
            finished = listOf(FinishedTitle("tt9", "movie", "Nine", at = 20)),
            caughtUp = listOf(CaughtUpShow("kitsu:5", "series", "Anime", lastVideoId = "kitsu:5:7", at = 10))
        )
        val main = BackupProfile(
            name = "Me", isPrimary = true, avatarColorHex = "#E53935",
            settings = buildJsonObject { put("layout_settings", buildJsonObject { put("hero_enabled", true) }) },
            progress = progress, addons = listOf(DeviceAddon("https://a.example/manifest.json", name = "A"))
        )
        val shared = BackupProfile(name = "Sam", isPrimary = false, usesPrimaryAddons = true, hadPin = true, addons = listOf(DeviceAddon("x")))
        val backup = TvBackupFormat.write(listOf(main, shared), includeAddons = true, leftOut = listOf("Kids"), now = 1000)

        assertEquals("fetch-backup", backup["format"]!!.jsonPrimitive.content)
        assertEquals(listOf("Kids"), backup["leftOut"]!!.jsonArray.map { it.jsonPrimitive.content })
        val (first, second) = backup["profiles"]!!.jsonArray.map { it.jsonObject }
        assertEquals("fetch-profile", first["format"]!!.jsonPrimitive.content)
        assertEquals("Me", first["profile"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(true), first["primary"])
        val tvProgress = first["progress"]!!.jsonObject
        // Next Up and Trakt's point stay out; an episode is keyed as the TV keys it.
        assertEquals(setOf("tt1_s2e3", "tt2"), tvProgress.keys)
        assertEquals(JsonPrimitive(1_000_000L), tvProgress["tt1_s2e3"]!!.jsonObject["position"])
        val watched = first["watched"]!!.jsonArray.map { it.jsonObject }
        // An anime episode numbered without a season can't be told apart as one: left out.
        assertEquals(listOf("tt1", "tt9", "tt5"), watched.map { it["contentId"]!!.jsonPrimitive.content })
        assertEquals(listOf("2", "null", "null"), watched.map { it["season"]?.jsonPrimitive?.content ?: "null" })
        assertEquals(listOf("Title tt1", "Nine", "tt5"), watched.map { it["title"]!!.jsonPrimitive.content })
        assertEquals(JsonPrimitive(20L), watched[1]["watchedAt"])
        assertEquals(JsonArray(listOf(JsonPrimitive("https://a.example/manifest.json"))), first["addons"]!!.jsonObject["urls"])
        // A profile on the main profile's addons has none of its own in the file.
        assertNull(second["addons"])
        assertEquals(JsonPrimitive(true), second["hadPin"])
        assertEquals(JsonPrimitive(true), second["usesPrimaryAddons"])
    }

    @Test
    fun `a backup written here reads back the same`() {
        val progress = ProgressFile(
            entries = listOf(entry("tt1", "tt1:2:3", season = 2, episode = 3, at = 40)),
            watched = listOf("tt1:2:2", "tt9"),
            finished = listOf(FinishedTitle("tt9", "movie", "Nine", at = 20))
        )
        val main = BackupProfile(name = "Me", isPrimary = true, avatarColorHex = "#E53935", progress = progress)
        val read = TvBackupFormat.read(TvBackupFormat.write(listOf(main), includeAddons = false, leftOut = emptyList(), now = 1000))
        val back = read.profiles.single()
        assertEquals("Me", back.name)
        assertEquals(progress.entries, back.progress.entries)
        assertEquals(listOf("tt1:2:2", "tt9"), back.progress.watched)
        assertNull(back.addons)
    }

    @Test
    fun `restoring keeps what was watched here since the backup`() {
        val local = ProgressFile(
            entries = listOf(entry("tt1", at = 200), entry("tt3", at = 10)),
            watched = listOf("tt5"),
            finished = listOf(FinishedTitle("tt6", "movie", "Six", at = 300))
        )
        val incoming = ProgressFile(
            entries = listOf(
                entry("tt1", position = 5, at = 100), // older than here: kept as here
                entry("tt2", at = 100), // new here
                entry("tt3", position = 7, at = 50), // newer than here: wins
                entry("tt5", at = 100), // finished here: stays finished
                entry("tt6", at = 100) // finished here after the backup's point
            ),
            watched = listOf("tt4"),
            finished = listOf(FinishedTitle("tt4", "movie", "Four", at = 150))
        )
        val merged = TvBackupFormat.mergeProgress(local, incoming)
        assertEquals(listOf("tt1", "tt3", "tt2"), merged.entries.map { it.contentId })
        assertEquals(1_000_000L, merged.entries.first { it.contentId == "tt1" }.positionMs)
        assertEquals(7L, merged.entries.first { it.contentId == "tt3" }.positionMs)
        assertEquals(listOf("tt5", "tt4"), merged.watched)
        assertEquals(listOf("tt6", "tt4"), merged.finished.map { it.contentId })
    }

    @Test
    fun `a resume point the backup finished after leaves and a newer one stays`() {
        val local = ProgressFile(
            entries = listOf(
                entry("tt1", at = 100), // watched to the end on the backup's TV
                entry("tt2", at = 100), // finished there after this point
                entry("tt3", at = 300), // rewatched here after it was finished there
                entry("tt4", at = 100) // watched here too, so a rewatch
            ),
            watched = listOf("tt4")
        )
        val incoming = ProgressFile(
            watched = listOf("tt1", "tt4"),
            finished = listOf(FinishedTitle("tt2", "movie", "Two", at = 200), FinishedTitle("tt3", "movie", "Three", at = 200))
        )
        val merged = TvBackupFormat.mergeProgress(local, incoming)
        assertEquals(listOf("tt3", "tt4"), merged.entries.map { it.contentId })
    }

    @Test
    fun `a show back in progress from the backup leaves the caught-up list`() {
        val local = ProgressFile(caughtUp = listOf(CaughtUpShow("tt1", "series", "Show", lastVideoId = "tt1:1:9", at = 10)))
        val merged = TvBackupFormat.mergeProgress(local, ProgressFile(entries = listOf(entry("tt1", "tt1:2:1", season = 2, episode = 1, at = 20))))
        assertEquals(listOf("tt1"), merged.entries.map { it.contentId })
        assertTrue(merged.caughtUp.isEmpty())
    }

    @Test
    fun `the main profile restores into the main one and others by name`() {
        val main = DeviceProfile(DeviceProfile.PRIMARY_SLOT, "Me")
        val sam = DeviceProfile(2, "Sam ")
        val profiles = listOf(main, sam)
        assertEquals(main, TvBackupFormat.matchProfile(BackupProfile("Alex", isPrimary = true), profiles))
        assertEquals(sam, TvBackupFormat.matchProfile(BackupProfile(" SAM", isPrimary = false), profiles))
        assertNull(TvBackupFormat.matchProfile(BackupProfile("Guest", isPrimary = false), profiles))
        // The main one already taken: by name.
        assertEquals(sam, TvBackupFormat.matchProfile(BackupProfile("Sam", isPrimary = true), listOf(sam)))
    }

    @Test
    fun `restored settings replace the features the backup has and keep the rest`() {
        val current = buildJsonObject {
            put("features", buildJsonObject {
                put("layout_settings", buildJsonObject { put("hero_enabled", true) })
                put("playback_settings", buildJsonObject { put("autoplay", true) })
            })
            put("other", 1)
        }
        val restored = TvBackupFormat.withFeatures(current, buildJsonObject {
            put("layout_settings", buildJsonObject { put("hero_enabled", false) })
        })
        val features = restored["features"] as JsonObject
        assertEquals(buildJsonObject { put("hero_enabled", false) }, features["layout_settings"])
        assertEquals(buildJsonObject { put("autoplay", true) }, features["playback_settings"])
        assertEquals(JsonPrimitive(1), restored["other"])
    }

    @Test
    fun `watched ids are read by the titles they belong to`() {
        val known = setOf("kitsu:5", "tt1")
        assertEquals(TvBackupFormat.VideoMark("kitsu:5", 1, 7), TvBackupFormat.parseVideoId("kitsu:5:1:7", known))
        assertEquals(TvBackupFormat.VideoMark("tt1", null, null), TvBackupFormat.parseVideoId("tt1", known))
        assertEquals(TvBackupFormat.VideoMark("tt2", 3, 4), TvBackupFormat.parseVideoId("tt2:3:4", known))
        // Which part of an unknown id is the title can't be told.
        assertNull(TvBackupFormat.parseVideoId("kitsu:9:3", known))
        assertNull(TvBackupFormat.parseVideoId("kitsu:5:7", known))
    }

    @Test
    fun `a profile's age limit is carried as the Android TV's parental limits`() {
        assertNull(TvBackupFormat.parental(isKidsProfile = false, maxRating = null, allowUnrated = true))
        assertEquals(
            buildJsonObject { put("isKidsProfile", true); put("maxLevel", "OLDER_KIDS"); put("allowUnrated", false) },
            TvBackupFormat.parental(isKidsProfile = true, maxRating = "older_kids", allowUnrated = false)
        )
    }
}
