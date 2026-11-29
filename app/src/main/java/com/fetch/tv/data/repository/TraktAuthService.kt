package com.fetch.tv.data.repository

import android.content.Context
import android.util.Log
import com.fetch.tv.BuildConfig
import com.fetch.tv.R
import com.fetch.tv.data.local.AuthSessionNoticeDataStore
import com.fetch.tv.data.local.TraktAuthDataStore
import com.fetch.tv.data.local.TraktAuthState
import com.fetch.tv.data.remote.api.TraktApi
import com.fetch.tv.data.remote.dto.trakt.TraktDeviceCodeRequestDto
import com.fetch.tv.data.remote.dto.trakt.TraktDeviceCodeResponseDto
import com.fetch.tv.data.remote.dto.trakt.TraktDeviceTokenRequestDto
import com.fetch.tv.data.remote.dto.trakt.TraktRefreshTokenRequestDto
import com.fetch.tv.data.remote.dto.trakt.TraktRevokeRequestDto
import com.fetch.tv.data.remote.dto.trakt.TraktTokenResponseDto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import com.fetch.tv.core.util.runSuspendCatching

sealed interface TraktTokenPollResult {
    data object Pending : TraktTokenPollResult
    data object AlreadyUsed : TraktTokenPollResult
    data object Expired : TraktTokenPollResult
    data object Denied : TraktTokenPollResult
    data class SlowDown(val pollIntervalSeconds: Int) : TraktTokenPollResult
    data class Approved(val username: String?) : TraktTokenPollResult
    data class Failed(val reason: String) : TraktTokenPollResult
    /** The poll never reached Trakt; the device code is still good, so the caller may poll again. */
    data class NetworkError(val reason: String) : TraktTokenPollResult
}

@Singleton
class TraktAuthService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val traktApi: TraktApi,
    private val traktAuthDataStore: TraktAuthDataStore,
    private val authSessionNoticeDataStore: AuthSessionNoticeDataStore
) {
    private val refreshLeewaySeconds = 60L
    private val writeRequestMutex = Mutex()
    // One lock per profile: two profiles' refreshes don't contend, and one profile's
    // refresh can't be serialised behind (and then read the state of) another's.
    private val tokenRefreshMutexes = ConcurrentHashMap<Int, Mutex>()
    private var lastWriteRequestAtMs = 0L
    private val minWriteIntervalMs = 1_000L
    private val transientRetryStatusCodes = setOf(502, 503, 504, 520, 521, 522)
    private val nonRetryableStatusCodes = setOf(400, 403, 404, 405, 409, 412, 420, 422, 423, 426)

    @Volatile private var circuitOpenUntilMs = 0L
    private val circuitFailures = AtomicInteger(0)
    private val circuitBaseCooldownMs = 5 * 60_000L
    private val circuitMaxCooldownMs = 60 * 60_000L

    private val rateLimitWindowMs = 5 * 60_000L
    private val rateLimitMaxCalls = 900
    private val getRequestTimestamps = ArrayDeque<Long>()
    private val rateLimitMutex = Mutex()

    private fun isCircuitOpen(): Boolean {
        return System.currentTimeMillis() < circuitOpenUntilMs
    }

    fun isCircuitClosed(): Boolean = !isCircuitOpen()

    private fun tripCircuit(reason: String) {
        val failures = circuitFailures.incrementAndGet()
        val cooldownMs = (circuitBaseCooldownMs shl (failures - 1).coerceAtMost(4))
            .coerceAtMost(circuitMaxCooldownMs)
        circuitOpenUntilMs = System.currentTimeMillis() + cooldownMs
        Log.w("TraktAuthService",
            "Circuit breaker OPEN: $reason (failures=$failures, cooldown=${cooldownMs / 1000}s)")
    }

    private fun resetCircuit() {
        if (circuitFailures.get() > 0) {
            trace("Circuit breaker reset after successful request")
        }
        circuitFailures.set(0)
        circuitOpenUntilMs = 0L
    }

    private suspend fun acquireGetRateSlot() {
        rateLimitMutex.withLock {
            val now = System.currentTimeMillis()
            val windowStart = now - rateLimitWindowMs
            while (getRequestTimestamps.isNotEmpty() && getRequestTimestamps.first() < windowStart) {
                getRequestTimestamps.removeFirst()
            }
            if (getRequestTimestamps.size >= rateLimitMaxCalls) {
                val oldestInWindow = getRequestTimestamps.first()
                val waitMs = oldestInWindow + rateLimitWindowMs - now + 100L
                if (waitMs > 0) {
                    Log.w("TraktAuthService",
                        "GET rate limit approaching (${getRequestTimestamps.size}/$rateLimitMaxCalls in window), delaying ${waitMs}ms")
                    delay(waitMs)
                }
                val afterDelay = System.currentTimeMillis()
                val newWindowStart = afterDelay - rateLimitWindowMs
                while (getRequestTimestamps.isNotEmpty() && getRequestTimestamps.first() < newWindowStart) {
                    getRequestTimestamps.removeFirst()
                }
            }
            getRequestTimestamps.addLast(System.currentTimeMillis())
        }
    }

    private fun trace(message: String) {
        if (BuildConfig.DEBUG) {
            Log.d("TraktAuthService", message)
        }
    }

    private fun traktRedirectUri(): String {
        return BuildConfig.TRAKT_REDIRECT_URI.ifBlank { "urn:ietf:wg:oauth:2.0:oob" }
    }

    fun hasRequiredCredentials(): Boolean {
        return BuildConfig.TRAKT_CLIENT_ID.isNotBlank()
    }

    // Trakt no longer issues a client secret to new apps; older apps may still send theirs.
    private fun traktClientSecret(): String? = BuildConfig.TRAKT_CLIENT_SECRET.ifBlank { null }

    suspend fun getCurrentAuthState(): TraktAuthState = traktAuthDataStore.getCurrentState()

    suspend fun getCurrentAuthState(profileId: Int): TraktAuthState = traktAuthDataStore.getCurrentState(profileId)

    private suspend fun authState(profileId: Int): TraktAuthState =
        traktAuthDataStore.getCurrentState(profileId)

    suspend fun startDeviceAuth(): Result<TraktDeviceCodeResponseDto> {
        if (!hasRequiredCredentials()) {
            return Result.failure(IllegalStateException(context.getString(R.string.trakt_error_missing_credentials)))
        }

        // Reuse an existing, still-valid device flow if one is already active.
        // This avoids re-hitting /oauth/device/code (which is tightly rate-limited
        // by Trakt) when the user navigates back to the login screen or taps the
        // Connect button twice in a row — see issue #1197.
        val profileId = traktAuthDataStore.activeProfileId()
        val state = authState(profileId)
        val existingExpiresAt = state.expiresAt
        val existingCode = state.deviceCode
        if (
            !existingCode.isNullOrBlank() &&
            existingExpiresAt != null &&
            System.currentTimeMillis() < existingExpiresAt
        ) {
            return Result.success(
                TraktDeviceCodeResponseDto(
                    deviceCode = existingCode,
                    userCode = state.userCode.orEmpty(),
                    verificationUrl = state.verificationUrl.orEmpty(),
                    expiresIn = ((existingExpiresAt - System.currentTimeMillis()) / 1000L)
                        .coerceAtLeast(0L)
                        .toInt(),
                    interval = state.pollInterval ?: 5
                )
            )
        }

        // Issue a request, auto-retrying once on a transient 429 using the
        // Retry-After header when the server supplies a short back-off.
        suspend fun requestOnce(): Response<TraktDeviceCodeResponseDto> =
            traktApi.requestDeviceCode(
                TraktDeviceCodeRequestDto(clientId = BuildConfig.TRAKT_CLIENT_ID)
            )

        var response = try {
            requestOnce()
        } catch (e: IOException) {
            return Result.failure(IllegalStateException(context.getString(R.string.trakt_error_network_retry)))
        }

        if (response.code() == 429) {
            val retryAfterSeconds = response.headers()["Retry-After"]?.toLongOrNull()
            if (retryAfterSeconds != null && retryAfterSeconds in 1L..10L) {
                delay(retryAfterSeconds * 1000L)
                response = try {
                    requestOnce()
                } catch (e: IOException) {
                    return Result.failure(IllegalStateException(context.getString(R.string.trakt_error_network_retry)))
                }
            }
        }

        val body = response.body()
        if (response.isSuccessful && body != null) {
            traktAuthDataStore.saveDeviceFlow(profileId, body)
            return Result.success(body)
        }

        if (response.code() == 429) {
            val retryAfter = response.headers()["Retry-After"]?.toLongOrNull()
            val minutes = ((retryAfter ?: 300L) + 59L) / 60L
            return Result.failure(
                IllegalStateException(context.getString(R.string.trakt_error_rate_limited_minutes, minutes))
            )
        }

        return Result.failure(
            IllegalStateException(context.getString(R.string.trakt_error_failed_start_code, response.code()))
        )
    }

    suspend fun pollDeviceToken(): TraktTokenPollResult {
        if (!hasRequiredCredentials()) {
            return TraktTokenPollResult.Failed(context.getString(R.string.trakt_error_missing_credentials))
        }

        // Pin the profile that started the device flow: if the user switches profile while
        // the poll is in flight, the approved tokens still belong to this one.
        val profileId = traktAuthDataStore.activeProfileId()
        val state = authState(profileId)
        val deviceCode = state.deviceCode
        if (deviceCode.isNullOrBlank()) {
            return TraktTokenPollResult.Failed(context.getString(R.string.trakt_error_no_active_device_code))
        }

        val response = try {
            traktApi.requestDeviceToken(
                TraktDeviceTokenRequestDto(
                    code = deviceCode,
                    clientId = BuildConfig.TRAKT_CLIENT_ID,
                    clientSecret = traktClientSecret()
                )
            )
        } catch (e: IOException) {
            return TraktTokenPollResult.NetworkError(context.getString(R.string.trakt_error_network_will_retry))
        }

        val tokenBody = response.body()
        if (response.isSuccessful && tokenBody != null) {
            // Under the refresh lock, so a refresh of the old grant that fails while this
            // is saved can't clear the grant the user just approved. fetchUserSettings stays
            // outside: it can refresh, and the mutex isn't reentrant.
            tokenRefreshMutexes.getOrPut(profileId) { Mutex() }.withLock {
                // Drop any name kept from a grant Trakt rejected: the user may have approved
                // a different account, and fetchUserSettings below records the right one.
                traktAuthDataStore.saveUser(profileId, username = null, userSlug = null)
                traktAuthDataStore.saveToken(profileId, tokenBody)
            }
            authSessionNoticeDataStore.markTraktAuthenticated()
            resetCircuit()
            traktAuthDataStore.clearDeviceFlow(profileId)
            val user = fetchUserSettings(profileId)
            return TraktTokenPollResult.Approved(user)
        }

        return when (response.code()) {
            400 -> TraktTokenPollResult.Pending
            409 -> {
                traktAuthDataStore.clearDeviceFlow(profileId)
                TraktTokenPollResult.AlreadyUsed
            }
            404 -> {
                traktAuthDataStore.clearDeviceFlow(profileId)
                TraktTokenPollResult.Failed(context.getString(R.string.trakt_error_invalid_device_code))
            }
            410 -> {
                traktAuthDataStore.clearDeviceFlow(profileId)
                TraktTokenPollResult.Expired
            }
            418 -> {
                traktAuthDataStore.clearDeviceFlow(profileId)
                TraktTokenPollResult.Denied
            }
            429 -> {
                val nextInterval = ((state.pollInterval ?: 5) + 5).coerceAtMost(60)
                traktAuthDataStore.updatePollInterval(profileId, nextInterval)
                TraktTokenPollResult.SlowDown(nextInterval)
            }
            else -> TraktTokenPollResult.Failed(
                context.getString(R.string.trakt_error_token_polling_failed_code, response.code())
            )
        }
    }

    suspend fun refreshTokenIfNeeded(force: Boolean = false): Boolean =
        refreshTokenIfNeeded(traktAuthDataStore.activeProfileId(), force)

    /**
     * Refreshes [profileId]'s tokens. Every read and write goes to that profile's store,
     * so a profile switch during the network call can't save the rotated pair onto, or
     * clear the tokens of, whichever profile happens to be active when it returns.
     */
    private suspend fun refreshTokenIfNeeded(profileId: Int, force: Boolean): Boolean {
        if (!hasRequiredCredentials()) return false

        val mutex = tokenRefreshMutexes.getOrPut(profileId) { Mutex() }
        return mutex.withLock {
            val state = authState(profileId)
            val refreshToken = state.refreshToken ?: return@withLock false
            if (!force && !isTokenExpiredOrExpiring(state)) {
                trace("refreshTokenIfNeeded: token still valid, skip refresh")
                return@withLock true
            }

            trace("refreshTokenIfNeeded: refreshing token (force=$force)")
            var usedRefreshToken = refreshToken
            var retriedRejection = false
            var tokenBody: TraktTokenResponseDto? = null
            while (tokenBody == null) {
                val response = try {
                    traktApi.refreshToken(
                        TraktRefreshTokenRequestDto(
                            refreshToken = usedRefreshToken,
                            clientId = BuildConfig.TRAKT_CLIENT_ID,
                            clientSecret = traktClientSecret(),
                            redirectUri = traktRedirectUri()
                        )
                    )
                } catch (e: IOException) {
                    // Transient: keep the stored tokens and try again on the next request.
                    Log.w("TraktAuthService", "Network error while refreshing token", e)
                    return@withLock false
                }

                val body = response.body()
                if (response.isSuccessful && body != null) {
                    tokenBody = body
                    continue
                }
                val code = response.code()
                trace("refreshTokenIfNeeded: failed code=$code")
                if (code == 403) {
                    // 403 means the app's API key is invalid or unapproved, not that this
                    // user's grant is gone, so signing the user out wouldn't fix it.
                    tripCircuit("Token refresh returned 403")
                    return@withLock false
                }
                if (code != 400 && code != 401) return@withLock false

                // A rejected refresh can follow one whose response was lost, or one made
                // elsewhere that already rotated the pair. Re-read the stored token and try
                // once more before asking the user to reconnect.
                if (!retriedRejection) {
                    retriedRejection = true
                    usedRefreshToken = authState(profileId).refreshToken ?: return@withLock false
                    continue
                }
                invalidateCredentials(profileId, code)
                return@withLock false
            }
            val newToken = tokenBody ?: return@withLock false

            traktAuthDataStore.saveToken(profileId, newToken)
            authSessionNoticeDataStore.markTraktAuthenticated()
            resetCircuit()
            trace("refreshTokenIfNeeded: success")
            true
        }
    }

    suspend fun revokeAndLogout() {
        val profileId = traktAuthDataStore.activeProfileId()
        val state = authState(profileId)
        if (hasRequiredCredentials()) {
            state.accessToken?.let { accessToken ->
                runSuspendCatching {
                    traktApi.revokeToken(
                        TraktRevokeRequestDto(
                            token = accessToken,
                            clientId = BuildConfig.TRAKT_CLIENT_ID,
                            clientSecret = traktClientSecret()
                        )
                    )
                }
            }
        }
        authSessionNoticeDataStore.markTraktExplicitLogout()
        traktAuthDataStore.clearAuth(profileId)
    }

    suspend fun fetchUserSettings(): String? = fetchUserSettings(traktAuthDataStore.activeProfileId())

    private suspend fun fetchUserSettings(profileId: Int): String? {
        val response = executeAuthorizedRequest(profileId) { authHeader ->
            traktApi.getUserSettings(authorization = authHeader)
        } ?: return null

        if (!response.isSuccessful) return null

        val username = response.body()?.user?.username
        val slug = response.body()?.user?.ids?.slug
        traktAuthDataStore.saveUser(profileId, username = username, userSlug = slug)
        return username
    }

    suspend fun <T> executeAuthorizedRequest(
        call: suspend (authorizationHeader: String) -> Response<T>
    ): Response<T>? = executeAuthorizedRequest(traktAuthDataStore.activeProfileId(), call)

    /** A request with [profileId]'s token, whichever profile is active when it runs. */
    suspend fun <T> executeAuthorizedRequest(
        profileId: Int,
        call: suspend (authorizationHeader: String) -> Response<T>
    ): Response<T>? {
        if (isCircuitOpen()) {
            trace("authorized request: circuit breaker is OPEN, skipping request")
            return null
        }

        var token = getValidAccessToken(profileId) ?: return null
        var retriedAuth = false
        var retriedRateLimit = false
        var retriedTransient = false
        var retriedNetwork = false

        while (true) {
            acquireGetRateSlot()

            val response = try {
                call("Bearer $token")
            } catch (e: IOException) {
                if (!retriedNetwork) {
                    trace("authorized request: network error, retrying once")
                    delay(1_000L)
                    retriedNetwork = true
                    continue
                }
                Log.w("TraktAuthService", "Network error during authorized request", e)
                return null
            }

            val code = response.code()

            if (response.isSuccessful) {
                resetCircuit()
                return response
            }

            if (code == 403) {
                tripCircuit("403 Forbidden (invalid API key or unapproved app) for ${responseTarget(response)}")
                return response
            }

            if (code == 423) {
                tripCircuit("423 Locked User Account for ${responseTarget(response)}")
                return response
            }

            if (code in nonRetryableStatusCodes) {
                trace("authorized request: non-retryable $code for ${responseTarget(response)}")
                return response
            }

            if (code == 401 && !retriedAuth) {
                val refreshed = refreshTokenIfNeeded(profileId, force = true)
                if (refreshed) {
                    trace("authorized request: 401 for ${responseTarget(response)}, retrying after token refresh")
                    token = authState(profileId).accessToken ?: return response
                    retriedAuth = true
                    continue
                }
                tripCircuit("401 Unauthorized and token refresh failed for ${responseTarget(response)}")
                return response
            }

            if (code == 429 && !retriedRateLimit) {
                val waitSeconds = delayForRetryAfter(response = response, fallbackSeconds = 2L, maxSeconds = 60L)
                trace("authorized request: 429 for ${responseTarget(response)}, retrying in ${waitSeconds}s")
                retriedRateLimit = true
                continue
            }

            if (code in transientRetryStatusCodes && !retriedTransient) {
                val waitSeconds = delayForRetryAfter(response = response, fallbackSeconds = 30L, maxSeconds = 30L)
                trace("authorized request: transient $code for ${responseTarget(response)}, retrying in ${waitSeconds}s")
                retriedTransient = true
                continue
            }

            return response
        }
    }

    suspend fun <T> executePublicRequest(
        call: suspend () -> Response<T>
    ): Response<T>? {
        if (isCircuitOpen()) {
            trace("public request: circuit breaker is OPEN, skipping request")
            return null
        }

        var retriedRateLimit = false
        var retriedTransient = false
        var retriedNetwork = false

        while (true) {
            acquireGetRateSlot()

            val response = try {
                call()
            } catch (e: IOException) {
                if (!retriedNetwork) {
                    trace("public request: network error, retrying once")
                    delay(1_000L)
                    retriedNetwork = true
                    continue
                }
                Log.w("TraktAuthService", "Network error during public request", e)
                return null
            }

            val code = response.code()

            if (response.isSuccessful) {
                resetCircuit()
                return response
            }

            if (code == 423) {
                tripCircuit("423 Locked User Account for ${responseTarget(response)}")
                return response
            }

            if (code == 401 || code == 403 || code in nonRetryableStatusCodes) {
                trace("public request: non-retryable $code for ${responseTarget(response)}")
                return response
            }

            if (code == 429 && !retriedRateLimit) {
                val waitSeconds = delayForRetryAfter(response = response, fallbackSeconds = 2L, maxSeconds = 60L)
                trace("public request: 429 for ${responseTarget(response)}, retrying in ${waitSeconds}s")
                retriedRateLimit = true
                continue
            }

            if (code in transientRetryStatusCodes && !retriedTransient) {
                val waitSeconds = delayForRetryAfter(response = response, fallbackSeconds = 30L, maxSeconds = 30L)
                trace("public request: transient $code for ${responseTarget(response)}, retrying in ${waitSeconds}s")
                retriedTransient = true
                continue
            }

            return response
        }
    }

    suspend fun <T> executeAuthorizedWriteRequest(
        call: suspend (authorizationHeader: String) -> Response<T>
    ): Response<T>? = executeAuthorizedWriteRequest(traktAuthDataStore.activeProfileId(), call)

    /** A write with [profileId]'s token, whichever profile is active when it runs. */
    suspend fun <T> executeAuthorizedWriteRequest(
        profileId: Int,
        call: suspend (authorizationHeader: String) -> Response<T>
    ): Response<T>? {
        writeRequestMutex.withLock {
            val now = System.currentTimeMillis()
            val waitMs = (lastWriteRequestAtMs + minWriteIntervalMs - now).coerceAtLeast(0L)
            if (waitMs > 0L) delay(waitMs)
            lastWriteRequestAtMs = System.currentTimeMillis()
        }
        return executeAuthorizedRequest(profileId, call)
    }

    private suspend fun getValidAccessToken(profileId: Int): String? {
        val state = authState(profileId)
        if (state.accessToken.isNullOrBlank()) return null
        if (refreshTokenIfNeeded(profileId, force = false)) {
            return authState(profileId).accessToken
        }
        return null
    }

    private fun isTokenExpiredOrExpiring(state: TraktAuthState): Boolean {
        val createdAt = state.createdAt ?: return true
        val expiresIn = state.expiresIn ?: return true
        val expiresAt = createdAt + expiresIn
        val nowSeconds = System.currentTimeMillis() / 1000L
        return nowSeconds >= (expiresAt - refreshLeewaySeconds)
    }

    private suspend fun delayForRetryAfter(
        response: Response<*>,
        fallbackSeconds: Long,
        maxSeconds: Long
    ): Long {
        val retryAfterSeconds = response.headers()["Retry-After"]
            ?.toLongOrNull()
            ?.coerceIn(1L, maxSeconds)
            ?: fallbackSeconds
        delay(retryAfterSeconds * 1000L)
        return retryAfterSeconds
    }

    private fun responseTarget(response: Response<*>): String {
        val requestUrl = response.raw().request.url
        return buildString {
            append(requestUrl.encodedPath)
            requestUrl.encodedQuery?.let {
                append('?')
                append(it)
            }
        }
    }

    private suspend fun invalidateCredentials(profileId: Int, statusCode: Int) {
        authSessionNoticeDataStore.markTraktReconnectRequired()
        // Keep the linked username so Settings can say which account needs reconnecting.
        traktAuthDataStore.clearTokensForReconnect(profileId)
        tripCircuit("Token refresh returned $statusCode")
    }
}
