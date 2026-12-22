package com.fetch.desktop.sync

import com.fetch.tv.core.streams.StreamBadgeFilter
import com.fetch.tv.core.streams.StreamBadgeImport
import com.fetch.tv.core.streams.StreamBadgeRules
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.core.streams.ranking.VideoCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Pushing the shared settings against the last sync's base (#1187). */
class SharedSettingsMergeTest {
    private val rules = StreamRankingRules()

    private fun blob(settings: RemoteSharedSettings, extra: String = ""): JsonObject {
        val shared = SyncSettingsBlob.withSharedSettings(null, settings)
        if (extra.isEmpty()) return shared
        // A key only a TV writes, which a push must keep.
        val features = shared["features"]!!.jsonObject.toMutableMap()
        features["tv_only"] = Json.parseToJsonElement(extra)
        return JsonObject(shared.toMutableMap().apply { put("features", JsonObject(features)) })
    }

    private fun rankingOf(blob: JsonObject): StreamRankingRules? = SyncSettingsBlob.sharedSettings(blob).rankingRules

    private fun theme(blob: JsonObject): String? = SyncSettingsBlob.sharedSettings(blob).theme

    @Test
    fun `a ranking edit made on the website survives a push with no ranking change here`() {
        val synced = RemoteSharedSettings(theme = "DARK", rankingRules = rules)
        val base = SyncSettingsBlob.sharedSlice(blob(synced))
        val websiteRules = rules.copy(preferHdr = false, maxSizeGb = 15.0)
        val remote = blob(synced.copy(rankingRules = websiteRules), extra = """{"k":{"type":"int","value":1}}""")

        // Everything this computer has, unchanged since the last sync: nothing to send.
        val merged = SyncSettingsBlob.mergeSharedSettings(remote, synced, base)
        assertFalse(merged.changed)
        assertEquals(websiteRules, rankingOf(merged.blob))
        assertEquals(remote, merged.blob)

        // A change to another key goes, and still leaves the website's ranking rules alone.
        val withLabels = SyncSettingsBlob.mergeSharedSettings(remote, synced.copy(showPosterLabels = false), base)
        assertTrue(withLabels.changed)
        assertEquals(websiteRules, rankingOf(withLabels.blob))
        assertEquals(false, SyncSettingsBlob.sharedSettings(withLabels.blob).showPosterLabels)
        assertEquals(remote["features"]!!.jsonObject["tv_only"], withLabels.blob["features"]!!.jsonObject["tv_only"])
    }

    @Test
    fun `ranking edits to different fields here and on the website are both kept`() {
        val synced = RemoteSharedSettings(rankingRules = rules)
        val base = SyncSettingsBlob.sharedSlice(blob(synced))
        val remote = blob(RemoteSharedSettings(rankingRules = rules.copy(preferHdr = false, preferredCodecs = listOf(VideoCodec.HEVC))))
        val local = RemoteSharedSettings(rankingRules = rules.copy(maxSizeGb = 20.0, preferredCodecs = listOf(VideoCodec.AV1)))

        val merged = SyncSettingsBlob.mergeSharedSettings(remote, local, base)
        assertTrue(merged.changed)
        assertEquals(
            rules.copy(preferHdr = false, maxSizeGb = 20.0, preferredCodecs = listOf(VideoCodec.AV1, VideoCodec.HEVC)),
            rankingOf(merged.blob)
        )
        // The base now holds this computer's rules, so the next push leaves the merged ones be.
        assertEquals(local.rankingRules, rankingOf(merged.base))
        val again = SyncSettingsBlob.mergeSharedSettings(merged.blob, local, merged.base)
        assertFalse(again.changed)
        assertEquals(rankingOf(merged.blob), rankingOf(again.blob))
    }

    private fun pack(url: String, vararg filters: String) = StreamBadgeImport(
        sourceUrl = url,
        filters = filters.map { StreamBadgeFilter(id = it, name = it, pattern = it) },
    )

    private fun badges(vararg packs: StreamBadgeImport) = RemoteSharedSettings(streamBadges = RemoteStreamBadges(rules = StreamBadgeRules(packs.toList())))

    private fun packsOf(blob: JsonObject): List<Pair<String, List<String>>>? =
        SyncSettingsBlob.sharedSettings(blob).streamBadges?.rules?.imports?.map { it.sourceUrl to it.filters.map { f -> f.id } }

    private fun hasBadgeKey(blob: JsonObject) =
        (blob["features"]?.jsonObject?.get("stream_badge_settings") as? JsonObject)?.containsKey("stream_badge_rules") == true

    @Test
    fun `badge packs changed here and on the website are both kept`() {
        val a = pack("https://a.test/badges.json", "4k")
        val base = SyncSettingsBlob.sharedSlice(blob(badges(a)))
        // The website added a pack; here a filter was added to the first.
        val remote = blob(badges(a, pack("https://b.test/badges.json", "hdr")))
        val merged = SyncSettingsBlob.mergeSharedSettings(remote, badges(pack("https://a.test/badges.json", "4k", "dv")), base)
        assertTrue(merged.changed)
        assertEquals(
            listOf("https://a.test/badges.json" to listOf("4k", "dv"), "https://b.test/badges.json" to listOf("hdr")),
            packsOf(merged.blob)
        )
    }

    @Test
    fun `a badge pack added on the website survives a push with no badge change here`() {
        val a = pack("https://a.test/badges.json", "4k")
        val base = SyncSettingsBlob.sharedSlice(blob(badges(a)))
        val remote = blob(badges(a, pack("https://b.test/badges.json", "hdr")))
        val merged = SyncSettingsBlob.mergeSharedSettings(remote, badges(a), base)
        assertFalse(merged.changed)
        assertEquals(remote, merged.blob)
    }

    @Test
    fun `no badge packs is still no key`() {
        val a = pack("https://a.test/badges.json", "4k")
        val b = pack("https://b.test/badges.json", "hdr")

        // Removed here, unchanged on the website: the key goes.
        val removed = SyncSettingsBlob.mergeSharedSettings(blob(badges(a)), badges(), SyncSettingsBlob.sharedSlice(blob(badges(a))))
        assertTrue(removed.changed)
        assertFalse(hasBadgeKey(removed.blob))

        // None here as last synced (no key in the base): the website's new pack stays.
        val none = SyncSettingsBlob.sharedSlice(blob(RemoteSharedSettings(theme = "DARK")))
        val kept = SyncSettingsBlob.mergeSharedSettings(blob(badges(b)), badges(), none)
        assertFalse(kept.changed)
        assertEquals(listOf("https://b.test/badges.json" to listOf("hdr")), packsOf(kept.blob))

        // Each side removed a different pack: the merge leaves none, so no key either.
        val both = SyncSettingsBlob.sharedSlice(blob(badges(a, b)))
        val emptied = SyncSettingsBlob.mergeSharedSettings(blob(badges(b)), badges(a), both)
        assertTrue(emptied.changed)
        assertFalse(hasBadgeKey(emptied.blob))
    }

    @Test
    fun `removing every pack here keeps one the website added meanwhile`() {
        val a = pack("https://a.test/badges.json", "4k")
        val b = pack("https://b.test/badges.json", "hdr")
        val base = SyncSettingsBlob.sharedSlice(blob(badges(a)))
        val merged = SyncSettingsBlob.mergeSharedSettings(blob(badges(a, b)), badges(), base)
        assertEquals(listOf("https://b.test/badges.json" to listOf("hdr")), packsOf(merged.blob))
    }

    @Test
    fun `while a badge change is pending, a pull keeps the badge rules it was made against`() {
        val a = pack("https://a.test/badges.json", "4k")
        val b = pack("https://b.test/badges.json", "hdr")
        val before = SyncSettingsBlob.sharedSlice(blob(badges(a).copy(theme = "DARK")))
        // The pull reads the website's new pack and theme.
        val pulled = SyncSettingsBlob.sharedSlice(blob(badges(a, b).copy(theme = "LIGHT")))
        val base = SyncSettingsBlob.withBadgeRulesOf(pulled, before)
        assertEquals("LIGHT", theme(base))
        assertEquals(listOf("https://a.test/badges.json" to listOf("4k")), packsOf(base))

        // The pending change (a filter added to the first pack) then keeps the website's pack.
        val pushed = SyncSettingsBlob.mergeSharedSettings(
            blob(badges(a, b).copy(theme = "LIGHT")),
            badges(pack("https://a.test/badges.json", "4k", "dv")),
            base
        )
        assertEquals(
            listOf("https://a.test/badges.json" to listOf("4k", "dv"), "https://b.test/badges.json" to listOf("hdr")),
            packsOf(pushed.blob)
        )

        // No badge rules in the old base: none in the new one either.
        assertFalse(hasBadgeKey(SyncSettingsBlob.withBadgeRulesOf(pulled, SyncSettingsBlob.sharedSlice(blob(RemoteSharedSettings(theme = "DARK"))))))
    }

    @Test
    fun `a setting changed only on the website survives a push`() {
        val synced = RemoteSharedSettings(theme = "DARK", showPosterLabels = true, audioLanguage = "en")
        val base = SyncSettingsBlob.sharedSlice(blob(synced))
        val remote = blob(synced.copy(theme = "OCEAN", audioLanguage = "fr"))
        // Here: the poster labels switched off, the theme and audio language as last synced.
        val merged = SyncSettingsBlob.mergeSharedSettings(remote, synced.copy(showPosterLabels = false), base)
        val result = SyncSettingsBlob.sharedSettings(merged.blob)
        assertEquals("OCEAN", result.theme)
        assertEquals("fr", result.audioLanguage)
        assertEquals(false, result.showPosterLabels)
    }

    @Test
    fun `a setting changed on both sides goes to this computer`() {
        val synced = RemoteSharedSettings(theme = "DARK")
        val base = SyncSettingsBlob.sharedSlice(blob(synced))
        val merged = SyncSettingsBlob.mergeSharedSettings(blob(RemoteSharedSettings(theme = "OCEAN")), RemoteSharedSettings(theme = "FOREST"), base)
        assertEquals("FOREST", theme(merged.blob))
    }

    @Test
    fun `with no base yet every field given is written, as before`() {
        val remote = blob(RemoteSharedSettings(theme = "OCEAN", rankingRules = rules.copy(preferHdr = false)), extra = """{"k":{"type":"int","value":1}}""")
        val local = RemoteSharedSettings(theme = "DARK", rankingRules = rules)
        val merged = SyncSettingsBlob.mergeSharedSettings(remote, local, base = null)
        assertEquals(SyncSettingsBlob.withSharedSettings(remote, local), merged.blob)
        assertEquals("DARK", theme(merged.blob))
        assertEquals(rules, rankingOf(merged.blob))
        // What was written is the base from now on.
        assertEquals(SyncSettingsBlob.withSharedSettings(null, local), merged.base)
    }

    @Test
    fun `the base is kept per website profile`() {
        val file = File(Files.createTempDirectory("settings").toFile(), "synced-settings.json")
        val store = SharedSettingsBaseStore(file)
        val scope = ProviderKeyBaseStore.scope("http://web.test", "profile-a")
        val base = SyncSettingsBlob.sharedSlice(blob(RemoteSharedSettings(theme = "DARK", rankingRules = rules)))
        assertNull(store.load(scope))
        store.save(scope, base)
        assertEquals(base, store.load(scope))
        assertNull(store.load(ProviderKeyBaseStore.scope("http://other.test", "profile-a")))
        assertNull(store.load(ProviderKeyBaseStore.scope("http://web.test", "profile-b")))
    }

    @Test
    fun `the base reads a value the desktop holds unchanged as unchanged`() {
        // As the website or a TV might write it: an int as a long, a set out of order.
        val remote = Json.parseToJsonElement(
            """{"version":1,"features":{"trakt_settings":{"continue_watching_days_cap":{"type":"long","value":30}},
               "player_settings":{"auto_skip_segment_types":{"type":"string_set","value":["outro","intro"]}}}}"""
        ).jsonObject
        val local = SyncSettingsBlob.sharedSettings(remote)
        val merged = SyncSettingsBlob.mergeSharedSettings(remote, local, SyncSettingsBlob.sharedSlice(remote))
        assertFalse(merged.changed)
        assertEquals("long", merged.blob["features"]!!.jsonObject["trakt_settings"]!!.jsonObject["continue_watching_days_cap"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a title hidden here and one hidden on a TV are both kept, and one brought back goes`() {
        fun title(id: String) = com.fetch.tv.data.hidden.HiddenTitle(listOf(id), "movie", id, hiddenAt = 1)
        val rules = com.fetch.tv.data.hidden.HiddenTitles
        val before = com.fetch.desktop.data.DesktopSettings(hiddenTitles = rules.hide(kotlinx.serialization.json.JsonObject(emptyMap()), title("tt1")))
        val remote = blob(before.toRemoteSharedSettings())
        val base = SyncSettingsBlob.sharedSlice(remote)
        val onTv = rules.withFeature(remote, rules.hide(rules.feature(remote), title("tt2")))
        val after = before.copy(hiddenTitles = rules.withHideWatched(rules.hide(rules.restore(before.hiddenTitles, title("tt1")), title("tt3")), true))
        val diff = after.toRemoteSharedSettings().changedFrom(before.toRemoteSharedSettings())!!
        val merged = SyncSettingsBlob.mergeSharedSettings(onTv, diff, base)
        val read = SyncSettingsBlob.sharedSettings(merged.blob).applyTo(after)
        val state = rules.read(read.hiddenTitles)
        assertEquals(setOf("tt2", "tt3"), state.titles.map { it.name }.toSet())
        assertEquals(true, state.hideWatched)
        // Nothing left to send, and a website without the feature leaves this computer's as it is.
        assertEquals(false, SyncSettingsBlob.mergeSharedSettings(merged.blob, after.toRemoteSharedSettings(), merged.base).changed)
        assertEquals(after.hiddenTitles, SyncSettingsBlob.sharedSettings(blob(RemoteSharedSettings(theme = "DARK"))).applyTo(after).hiddenTitles)
    }

    @Test
    fun `a show removed from Next Up here and one removed on a TV are both kept, and one restored here goes`() {
        fun dismissed(id: String) = com.fetch.tv.data.local.NextUpDismissal(id, season = 1, episode = 2, hadAired = true, dismissedAtMs = 5, title = id)
        val rules = com.fetch.tv.core.sync.SyncedNextUpDismissals
        val before = com.fetch.desktop.data.DesktopSettings(nextUpDismissals = mapOf("tt1" to dismissed("tt1").encode()))
        val remote = blob(before.toRemoteSharedSettings())
        val base = SyncSettingsBlob.sharedSlice(remote)
        val onTv = rules.with(remote, dismissed("tt2"))
        val after = before.copy(nextUpDismissals = mapOf("tt3" to dismissed("tt3").encode()))
        val diff = after.toRemoteSharedSettings().changedFrom(before.toRemoteSharedSettings())!!
        val merged = SyncSettingsBlob.mergeSharedSettings(onTv, diff, base)
        assertEquals(true, merged.changed)
        assertEquals(setOf("tt2", "tt3"), rules.from(merged.blob).byContentId.keys)
        assertEquals(setOf("tt2", "tt3"), SyncSettingsBlob.sharedSettings(merged.blob).applyTo(after).nextUpDismissals.keys)
        // Settled: nothing more to send, and a website that never had the list leaves this computer's.
        assertEquals(false, SyncSettingsBlob.mergeSharedSettings(merged.blob, after.toRemoteSharedSettings(), merged.base).changed)
        assertEquals(after.nextUpDismissals, SyncSettingsBlob.sharedSettings(blob(RemoteSharedSettings(theme = "DARK"))).applyTo(after).nextUpDismissals)
        // Every one restored on the TV is none here.
        val none = rules.without(rules.without(merged.blob, "tt2"), "tt3")
        assertEquals(emptyMap<String, String>(), SyncSettingsBlob.sharedSettings(none).applyTo(after).nextUpDismissals)
    }
}
