package com.fetch.desktop.data

import com.fetch.desktop.parental.ProfileTitleLists
import com.fetch.desktop.parental.toParentalTitle
import com.fetch.desktop.sync.RemoteStreamBadges
import com.fetch.desktop.sync.SyncMerge
import com.fetch.desktop.sync.SyncSettingsBlob
import com.fetch.desktop.sync.toRemoteSharedSettings
import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.core.parental.KidsRules
import com.fetch.tv.core.streams.StreamBadgeSettings
import com.fetch.tv.data.backup.BackupProfile
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.website.device.DeviceAddon
import com.fetch.tv.domain.model.PosterShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * This computer's profiles in the TV's whole-TV backup file
 * ([com.fetch.tv.data.backup.TvBackupFormat]), so a backup made here restores on a TV and the
 * other way round. API keys, sign-ins and PINs aren't in it, as on TV.
 */
object DesktopBackup {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    /** For limits and rules, where null ("no cap") and missing (the default) differ. */
    private val rulesJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Beside the TV's limits: this app's own (screen time, bedtime), which the TV skips. */
    private const val DESKTOP_LIMITS = "desktopLimits"

    /** What one profile keeps here that a backup carries. */
    data class ProfileData(
        val settings: DesktopSettings,
        val badges: StreamBadgeSettings,
        val progress: ProgressFile,
        val library: List<LibraryEntry>,
        val addons: List<String>,
        val disabledAddons: Set<String>,
        val titleLists: ProfileTitleLists
    )

    /**
     * Whether the backup page may read or change [profile] without its PIN: it has none, it is the
     * one open, or the main profile's PIN was typed to get here (it opens them all, as on TV).
     * The page is the main profile's.
     */
    fun mayUse(profile: DesktopProfile, open: DesktopProfile, main: DesktopProfile): Boolean =
        !profile.isLocked || profile.id == open.id || (open.isPrimary && main.isLocked)

    fun toBackup(profile: DesktopProfile, data: ProfileData): BackupProfile {
        val shared = data.settings.toRemoteSharedSettings().copy(streamBadges = RemoteStreamBadges.from(data.badges))
        return BackupProfile(
            name = profile.name,
            isPrimary = profile.isPrimary,
            avatarColorHex = profile.colorHex,
            avatarId = profile.avatarId,
            hadPin = profile.isLocked,
            usesPrimaryAddons = if (profile.isPrimary) null else profile.usesPrimaryAddons,
            settings = SyncSettingsBlob.withSharedSettings(null, shared)["features"] as? JsonObject,
            progress = data.progress,
            addons = data.addons.map { DeviceAddon(it, enabled = it !in data.disabledAddons) },
            parental = parental(profile, data.titleLists),
            library = JsonArray(data.library.map(::libraryItem))
        )
    }

    private fun libraryItem(entry: LibraryEntry): JsonObject {
        val item = json.encodeToJsonElement(LibraryEntry.serializer(), entry) as JsonObject
        // The TV writes the shape by its enum's name and reads no other.
        return JsonObject(item + ("posterShape" to JsonPrimitive(PosterShape.fromString(entry.posterShape).name)))
    }

    /** The titles of [items] not in [local] yet, after them; an item that can't be read is left out. */
    fun mergeLibrary(local: List<LibraryEntry>, items: JsonArray): List<LibraryEntry> {
        val read = items.mapNotNull { item ->
            try {
                json.decodeFromJsonElement(LibraryEntry.serializer(), item).let { it.copy(posterShape = it.posterShape.lowercase()) }
            } catch (_: Exception) {
                null
            }
        }
        return (local + read).distinctBy { it.id }
    }

    /** A backup's addons as this computer lists them: the links, and the ones switched off. */
    fun addonList(addons: List<DeviceAddon>): Pair<List<String>, Set<String>> {
        val list = addons.map { SyncMerge.canonicalAddonUrl(it.manifestUrl) to it.enabled }.distinctBy { SyncMerge.addonKey(it.first) }
        return list.map { it.first } to list.filter { !it.second }.mapTo(mutableSetOf()) { it.first }
    }

    // --- Parental limits (the TV's `ProfileTransfer.exportParental`) ---

    private fun parental(profile: DesktopProfile, lists: ProfileTitleLists): JsonObject? {
        val limits = profile.limits
        val rules = profile.kidsRules
        // The TV keeps approved titles on the allowed list, the website's copy here in the rules.
        val approved = rules?.approvedTitles.orEmpty().map { it.toParentalTitle() }.filter { it.ids.isNotEmpty() }
        val titles = lists.copy(allowed = (lists.allowed + approved).distinctBy { it.ids.sorted() })
        if (limits == ProfileLimits() && rules == null && titles.isEmpty) return null
        return JsonObject(buildMap {
            put("isKidsProfile", JsonPrimitive(limits.kidsProfile))
            CertificationLevel.fromName(limits.maxRating)?.let { put("maxLevel", JsonPrimitive(it.name)) }
            put("allowUnrated", JsonPrimitive(limits.allowUnrated))
            rules?.let { put("kidsRules", rulesJson.encodeToJsonElement(KidsRules.serializer(), it)) }
            if (!titles.isEmpty) put("titleLists", json.encodeToJsonElement(ProfileTitleLists.serializer(), titles))
            put(DESKTOP_LIMITS, rulesJson.encodeToJsonElement(ProfileLimits.serializer(), limits))
        })
    }

    /**
     * [profile] with the backup's limits and kids rules, each only where it has none: a restore
     * never loosens a profile, as on TV.
     */
    fun withParental(profile: DesktopProfile, parental: JsonObject?): DesktopProfile {
        if (parental == null) return profile
        fun flag(key: String) = (parental[key] as? JsonPrimitive)?.booleanOrNull
        val limits = if (profile.limits != ProfileLimits()) profile.limits else read(ProfileLimits.serializer(), parental[DESKTOP_LIMITS]) ?: ProfileLimits(
            maxRating = CertificationLevel.fromName((parental["maxLevel"] as? JsonPrimitive)?.contentOrNull)?.name,
            allowUnrated = flag("allowUnrated") ?: true,
            kidsProfile = flag("isKidsProfile") == true
        )
        val rules = profile.kidsRules ?: read(KidsRules.serializer(), parental["kidsRules"])
        return profile.copy(limits = limits, kidsRules = rules)
    }

    /**
     * [current] with the backup's hidden titles added; its always-allowed ones widen what a
     * profile sees, so they come only [withAllowed]: to a profile that had no kids rules, as on TV.
     */
    fun withTitleLists(current: ProfileTitleLists, parental: JsonObject?, withAllowed: Boolean): ProfileTitleLists {
        val lists = read(ProfileTitleLists.serializer(), parental?.get("titleLists")) ?: return current
        return ProfileTitleLists(
            hidden = (current.hidden + lists.hidden).distinctBy { it.ids.sorted() },
            allowed = if (withAllowed) (current.allowed + lists.allowed).distinctBy { it.ids.sorted() } else current.allowed
        )
    }

    private fun <T> read(serializer: kotlinx.serialization.KSerializer<T>, value: kotlinx.serialization.json.JsonElement?): T? =
        (value as? JsonObject)?.let { runCatching { json.decodeFromJsonElement(serializer, it) }.getOrNull() }
}

/** What a restore did, for its message. */
data class RestoreReport(
    val restored: List<String> = emptyList(),
    val added: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
    val needPin: List<String> = emptyList(),
    val unreadable: Int = 0,
    val settingsNotSaved: List<String> = emptyList()
)
