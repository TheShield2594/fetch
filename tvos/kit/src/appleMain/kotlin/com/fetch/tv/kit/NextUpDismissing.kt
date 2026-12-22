package com.fetch.tv.kit

import com.fetch.tv.core.sync.PendingNextUpDismissals
import com.fetch.tv.data.website.device.DeviceFiles
import com.fetch.tv.data.website.device.DeviceProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A show hidden from Up Next ([FetchKit.hiddenNextUp]), for Settings › Hidden from Up Next to bring back. */
class HiddenNextUpSummary(val contentId: String, val title: String)

/**
 * A profile's Next Up dismissals made on this Apple TV that its website doesn't have yet
 * ([pending]; see [PendingNextUpDismissals]), and the shows whose Next Up card was removed here
 * ([here]), whose hidden entry comes back once the dismissal no longer holds. [profileId] is the
 * website profile they were made for: another one in the slot starts afresh.
 */
@Serializable
internal data class NextUpDismissalFile(
    val profileId: String? = null,
    val pending: Map<String, String?> = emptyMap(),
    val here: Set<String> = emptySet(),
)

internal class NextUpDismissalStore(private val files: DeviceFiles) {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(slot: Int, profileId: String?): NextUpDismissalFile = files.read(path(slot))?.let {
        try {
            json.decodeFromString(NextUpDismissalFile.serializer(), it)
        } catch (_: Exception) {
            null
        }
    }?.takeIf { it.profileId == profileId } ?: NextUpDismissalFile(profileId)

    fun write(slot: Int, file: NextUpDismissalFile) {
        val empty = file.pending.isEmpty() && file.here.isEmpty()
        files.write(path(slot), if (empty) null else json.encodeToString(NextUpDismissalFile.serializer(), file))
    }

    private fun path(slot: Int) = DeviceProfile.folderOf(slot) + "next-up-dismissals.json"
}
