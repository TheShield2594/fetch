package com.fetch.tv.kit

import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.SimklClient
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.WatchProgressSourceOption
import com.fetch.tv.data.website.device.DeviceSecrets

/**
 * Simkl for each profile, as on the Android TV and desktop apps: a PIN sign-in (simkl.com/pin)
 * kept as `simkl.<slot>`. Simkl's tokens don't expire and it has no refresh: a 401 signs the
 * profile out.
 */
internal class SimklLink(
    client: SimklClient,
    /** This build has a Simkl client id (`SIMKL_CLIENT_ID` when it was built). */
    available: Boolean,
    secrets: DeviceSecrets,
    now: () -> Long,
    profileIdOf: (Int) -> String?
) : TrackerLink<SimklClient>(client, WatchProgressSourceOption.SIMKL, available, secrets, now, profileIdOf) {
    override suspend fun startAuth(): DeviceCode = client.startPinAuth()
    // The PIN is polled by the code people enter (Simkl's device code is the same).
    override suspend fun poll(code: DeviceCode): TokenPoll = client.pollPin(code.userCode)
    override suspend fun userName(tokens: TrackingTokens): String = client.userName(tokens)
    override suspend fun refresh(tokens: TrackingTokens): TrackingTokens =
        throw TrackingAuthException("Simkl has no refresh token")
    override suspend fun scrobble(tokens: TrackingTokens, action: ScrobbleAction, item: TrackedItem, percent: Float) =
        client.scrobble(tokens, action, item, percent)
    override suspend fun playback(tokens: TrackingTokens) = client.playback(tokens)
    override suspend fun watched(tokens: TrackingTokens) = client.watched(tokens)
    override suspend fun setHistory(tokens: TrackingTokens, item: TrackedItem, watched: Boolean) =
        if (watched) client.addToHistory(tokens, item) else client.removeFromHistory(tokens, item)
}
