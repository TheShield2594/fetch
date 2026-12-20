package com.fetch.tv.kit

import com.fetch.tv.data.backup.TvBackupFormat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

// The phone setup page's backup and restore (#1631): the Android TV's whole-TV backup file
// (shared TvBackupFormat), so a backup made on one restores on the other.

/** A profile a backup leaves out unless its PIN is given; the main one's PIN opens them all. */
class BackupLockedProfile(val slot: Int, val name: String, val isMain: Boolean)

/** A backup to save, as the file's text. [leftOut] names the profiles left out for want of a PIN. */
class BackupFile(val json: String, val leftOut: List<String>)

/**
 * What a restore did. [ok] when at least one profile was restored; [message] says what happened
 * in the words the phone shows, as the Android TV's.
 */
class BackupRestoreSummary(
    val ok: Boolean,
    val message: String,
    val restored: List<String>,
    val skipped: List<String>,
    /** Restored into the profile open now: the app loads its addons and Continue Watching again. */
    val changedOpenProfile: Boolean
)

/** What the phone asked to back up: `{"addons": true, "pins": {"2": "1234"}}`, pins by slot. */
internal class BackupRequest(val includeAddons: Boolean, val pins: Map<Int, String>) {
    companion object {
        /** PINs are 4 to 8 digits; anything longer isn't one. */
        private const val MAX_PIN_LENGTH = 16

        fun of(body: JsonObject): BackupRequest = BackupRequest(
            includeAddons = (body["addons"] as? JsonPrimitive)?.booleanOrNull == true,
            pins = (body["pins"] as? JsonObject).orEmpty().mapNotNull { (slot, pin) ->
                val number = slot.toIntOrNull() ?: return@mapNotNull null
                val value = (pin as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim().orEmpty()
                if (value.isEmpty() || value.length > MAX_PIN_LENGTH) null else number to value
            }.toMap()
        )
    }
}

/** The Android TV's words for a restore (`phone_web_backup_restored_*`), for an Apple TV. */
internal object BackupMessages {
    private const val SEPARATOR = ", "

    fun restored(
        restored: List<String>,
        skipped: List<String>,
        needPin: List<String>,
        unreadable: Int,
        settingsNotSaved: List<String> = emptyList(),
        settingsNeedSignIn: Boolean = false
    ): String = buildList {
        if (restored.isNotEmpty()) add("Restored ${restored.joinToString(SEPARATOR)}.")
        if (settingsNotSaved.isNotEmpty()) {
            add("The settings of ${settingsNotSaved.joinToString(SEPARATOR)} couldn’t be saved to your Fetch website. Restore again once it can be reached.")
        }
        if (settingsNeedSignIn) {
            add("Settings weren’t restored: this Apple TV uses the settings on your Fetch website. Sign in, then restore again.")
        }
        if (skipped.isNotEmpty()) {
            add(
                "Left out ${skipped.joinToString(SEPARATOR)}: this Apple TV has no profile of that name, or its profile has a PIN. " +
                    "Profiles come from your Fetch website; add it there, then restore again."
            )
        }
        if (needPin.isNotEmpty()) {
            add("${needPin.joinToString(SEPARATOR)} had a PIN on the TV the backup came from. PINs aren’t in a backup, so set one again on your Fetch website.")
        }
        if (unreadable == 1) add("1 profile in the backup couldn’t be read.")
        if (unreadable > 1) add("$unreadable profiles in the backup couldn’t be read.")
    }.joinToString(" ").ifBlank { FAILED }

    fun wrongPin(names: List<String>, lockedOut: Boolean): String = if (lockedOut) {
        "Too many wrong PINs for ${names.joinToString(SEPARATOR)}. Wait a while and try again."
    } else {
        "The PIN for ${names.joinToString(SEPARATOR)} is wrong. Nothing was saved."
    }

    const val FAILED = "Couldn’t restore the backup."
    const val NOT_A_BACKUP = TvBackupFormat.NOT_A_BACKUP
    const val BLOCKED = "This profile has parental limits. Open another profile on the Apple TV first."
}
