package com.fetch.tv.data.mediaserver

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** This TV's "Media server quality" ([ServerQuality]), for every profile: the connection is the TV's. */
@Singleton
class ServerQualityPreferences @Inject constructor(
    @param:ApplicationContext context: Context
) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val _maxBitrateKbps = MutableStateFlow(ServerQuality.normalized(preferences.getInt(KEY_MAX_BITRATE_KBPS, 0)))

    /** The limit in kbps; null for Original. */
    val maxBitrateKbps: StateFlow<Int?> = _maxBitrateKbps.asStateFlow()

    fun setMaxBitrateKbps(kbps: Int?) {
        val value = ServerQuality.normalized(kbps)
        preferences.edit { if (value == null) remove(KEY_MAX_BITRATE_KBPS) else putInt(KEY_MAX_BITRATE_KBPS, value) }
        _maxBitrateKbps.value = value
    }

    private companion object {
        const val PREFERENCES_NAME = "media_server_playback"
        const val KEY_MAX_BITRATE_KBPS = "max_bitrate_kbps"
    }
}
