package com.fetch.desktop.player

import com.fetch.desktop.AddonSubtitle
import com.fetch.desktop.PlayerSession
import com.fetch.desktop.data.JsonFile
import com.fetch.desktop.player.embedded.MpvTrack
import com.fetch.tv.core.player.RememberedTrackFallback
import com.fetch.tv.core.player.RememberedTrackPick
import com.fetch.tv.core.player.RememberedTracks
import com.fetch.tv.core.player.RememberedTracks.Companion.SUBTITLE_ADDON
import com.fetch.tv.core.player.RememberedTracks.Companion.SUBTITLE_FILE
import com.fetch.tv.core.player.RememberedTracks.Companion.SUBTITLE_OFF
import com.fetch.tv.core.player.RememberedTrackStore
import com.fetch.tv.core.player.SubtitleLanguages
import com.fetch.tv.core.player.TrackCandidate
import com.fetch.tv.data.mediaserver.client.ServerSubtitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

fun trackMemoryFile(dir: File) = JsonFile(File(dir, "tracks.json"), RememberedTrackStore.serializer()) { RememberedTrackStore() }

/**
 * The audio and subtitle tracks picked in the built-in player for each title, kept per profile on
 * this computer, and found again in its next file by the Android TV's rules ([RememberedTrackPick]).
 * A show's episodes share one. They come before the preferred languages in Settings; a track the
 * new file doesn't have leaves those in charge.
 *
 * Only what the viewer picks is kept: go through [pickAudio] and the subtitle picks for that, and
 * straight to mpv for anything the app chooses itself (Auto Sync's re-timed copies).
 */
class TrackMemory(private val store: JsonFile<RememberedTrackStore>, private val trailerPlaying: () -> Boolean = { false }) {
    private var titles = store.load()

    operator fun get(contentId: String): RememberedTracks? = titles[contentId]

    fun pickAudio(session: PlayerSession, track: MpvTrack) {
        session.mpv.selectAudio(track.id)
        remember(session) { it.withAudio(track) }
    }

    fun subtitlesOff(session: PlayerSession) {
        session.mpv.selectSubtitle(null)
        remember(session) { it.withSubtitle(SUBTITLE_OFF) }
    }

    /**
     * A subtitle track mpv has: the file's own, its media server's, or an added one, which is an addon's.
     * [copies] are Auto Sync's re-timed files and the addon subtitle each stands for.
     */
    fun pickSubtitle(session: PlayerSession, track: MpvTrack, copies: Map<String, String> = emptyMap()) {
        session.mpv.selectSubtitle(track.id)
        val url = track.externalFilename?.let { copies[it] ?: it }
        val server = session.serverSubtitles.firstOrNull { it.url == url }
        if (server != null) {
            // Kept as the file's: found again among the next file's by language. Its address carries the server's sign-in.
            return remember(session) { it.withSubtitle(SUBTITLE_FILE, language = server.language, name = server.title, forced = server.forced) }
        }
        val language = track.lang ?: session.addonSubtitles?.firstOrNull { it.url == url }?.language
        remember(session) { it.withSubtitle(track, url, language) }
    }

    /** An addon's subtitle, as mpv's [added] track when it has it already, else fetched under [label]. */
    fun pickAddonSubtitle(session: PlayerSession, subtitle: AddonSubtitle, added: MpvTrack?, label: String) {
        show(session, subtitle, added, label)
        remember(session) { it.withSubtitle(SUBTITLE_ADDON, language = subtitle.language, url = subtitle.url) }
    }

    /**
     * Puts the remembered tracks of [contentId] on in the file just loaded, once it has opened and
     * its tracks are known. [current] is whether that file is still the one playing. An addon's
     * subtitle waits for the addons ([askAddons]), and a media server's for mpv to add it;
     * audio or a subtitle picked meanwhile stands.
     */
    suspend fun restore(session: PlayerSession, contentId: String, current: () -> Boolean, askAddons: () -> Unit) {
        val remembered = titles[contentId] ?: return
        val mpv = session.mpv
        while (current() && !mpv.fileOpened) {
            if (mpv.failure != null) return
            delay(POLL_MS)
        }
        if (!current()) return
        if (titles[contentId]?.sameAudio(remembered) == true) {
            remembered.audioIn(mpv.tracks)?.takeUnless { it.selected }?.let { mpv.selectAudio(it.id) }
        }
        if (!stands(contentId, remembered)) return
        when (remembered.subtitle) {
            SUBTITLE_OFF -> mpv.selectSubtitle(null)
            SUBTITLE_FILE -> {
                val server = session.serverSubtitles
                fun allAdded() = server.all { s -> mpv.tracks.any { it.externalFilename == s.url } }
                withTimeoutOrNull(ADDED_TIMEOUT_MS) {
                    while (current() && remembered.subtitleIn(mpv.tracks, server) == null && !allAdded()) delay(POLL_MS)
                }
                if (!current() || !stands(contentId, remembered)) return
                remembered.subtitleIn(mpv.tracks, server)?.takeUnless { it.selected }?.let { mpv.selectSubtitle(it.id) }
            }
            SUBTITLE_ADDON -> {
                askAddons()
                withTimeoutOrNull(ADDONS_TIMEOUT_MS) { while (current() && session.addonSubtitles == null) delay(POLL_MS) }
                if (!current() || !stands(contentId, remembered)) return
                val subtitle = remembered.addonSubtitleIn(session.addonSubtitles.orEmpty()) ?: return
                show(session, subtitle, mpv.tracks.firstOrNull { it.type == "sub" && it.externalFilename == subtitle.url }, subtitle.language)
            }
        }
    }

    /** Whether [contentId]'s subtitle is still the [remembered] one; its audio may have been picked anew. */
    private fun stands(contentId: String, remembered: RememberedTracks) = titles[contentId]?.sameSubtitle(remembered) == true

    private fun show(session: PlayerSession, subtitle: AddonSubtitle, added: MpvTrack?, label: String) {
        if (added != null) session.mpv.selectSubtitle(added.id) else session.mpv.addSubtitle(subtitle.url, label, subtitle.language)
    }

    /** Nothing for a live channel, nor for a trailer played after a film, whose target is still the film's. */
    private fun remember(session: PlayerSession, change: (RememberedTracks) -> RememberedTracks) {
        val target = session.target ?: return
        if (session.channel != null || trailerPlaying()) return
        titles = titles.with(target.contentId, change)
        // A full or read-only disk costs the memory, not the pick.
        runCatching { store.save(titles) }
    }

    private companion object {
        const val POLL_MS = 50L
        const val ADDONS_TIMEOUT_MS = 15_000L
        const val ADDED_TIMEOUT_MS = 15_000L
    }
}

/** What a track is remembered by: its own title, else its codec and channels ("eac3 5.1"), which the fallback reads back. */
private val MpvTrack.memoryName: String?
    get() = title?.trim()?.takeIf { it.isNotEmpty() } ?: listOfNotNull(codec, channels).joinToString(" ").ifEmpty { null }

private fun MpvTrack.candidate() = TrackCandidate(lang, memoryName, codec, RememberedTrackFallback.channelCount(channels), forced)

internal fun RememberedTracks.withAudio(track: MpvTrack) = copy(audioLanguage = track.lang, audioName = track.memoryName)

internal fun RememberedTracks.withSubtitle(track: MpvTrack, url: String?, language: String?) =
    if (track.external) withSubtitle(SUBTITLE_ADDON, language = language, url = url)
    else withSubtitle(SUBTITLE_FILE, language = track.lang, name = track.title, forced = track.forced)

internal fun RememberedTracks.withSubtitle(kind: String, language: String? = null, name: String? = null, forced: Boolean = false, url: String? = null) =
    copy(subtitle = kind, subtitleLanguage = language, subtitleName = name, subtitleForced = forced, subtitleUrl = url)

internal fun RememberedTracks.sameSubtitle(other: RememberedTracks) =
    copy(audioLanguage = other.audioLanguage, audioName = other.audioName) == other

internal fun RememberedTracks.sameAudio(other: RememberedTracks) =
    audioLanguage == other.audioLanguage && audioName == other.audioName

internal fun RememberedTracks.audioIn(tracks: List<MpvTrack>): MpvTrack? {
    val audio = tracks.filter { it.type == "audio" }
    return RememberedTrackPick.audio(this, audio.map { it.candidate() })?.let(audio::get)
}

/** The file's own, or one of its media [server]'s files, which mpv knows only by address. */
internal fun RememberedTracks.subtitleIn(tracks: List<MpvTrack>, server: List<ServerSubtitle> = emptyList()): MpvTrack? {
    val subtitles = tracks.filter { it.type == "sub" }.mapNotNull { track ->
        if (!track.external) return@mapNotNull track to TrackCandidate(track.lang, track.title, forced = track.forced)
        server.firstOrNull { it.url == track.externalFilename }?.let { track to TrackCandidate(it.language, it.title, forced = it.forced) }
    }
    return RememberedTrackPick.subtitle(this, subtitles.map { it.second })?.let { subtitles[it].first }
}

/** The same link (the same episode again), else the first in the same language. */
internal fun RememberedTracks.addonSubtitleIn(subtitles: List<AddonSubtitle>): AddonSubtitle? =
    subtitles.firstOrNull { it.url == subtitleUrl } ?: subtitles.firstOrNull { SubtitleLanguages.matches(it.language, subtitleLanguage) }
