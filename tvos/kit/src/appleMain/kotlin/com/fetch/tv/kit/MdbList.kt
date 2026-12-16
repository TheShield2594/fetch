package com.fetch.tv.kit

import com.fetch.tv.data.mdblist.MdbListAccount
import com.fetch.tv.data.mdblist.MdbListAccountClient
import com.fetch.tv.data.mdblist.MdbListAuth
import com.fetch.tv.data.mdblist.MdbListException
import com.fetch.tv.data.mdblist.MdbListItem
import com.fetch.tv.data.mdblist.MdbListList
import com.fetch.tv.data.mdblist.MdbListPoll
import com.fetch.tv.data.tracking.DeviceCode
import com.fetch.tv.data.tracking.TokenPoll
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.website.device.DeviceSecrets
import com.fetch.tv.domain.model.MDBListRatings
import com.fetch.tv.domain.model.RottenTomatoesStatus

/**
 * One MDBList rating as a title page shows it: [label] ("IMDb") and [text] ("8.1", "93%"), in the
 * profile's order. [status] is Rotten Tomatoes' verdict for its two scores ("Certified Fresh",
 * "Rotten", "Verified Hot"…), else null.
 */
class RatingBadge(val provider: String, val label: String, val text: String, val status: String?)

internal fun MDBListRatings.statusOf(provider: String): String? = when (provider) {
    "tomatoes" -> tomatoesStatus
    "audience" -> audienceStatus
    else -> null
}?.let {
    when (it) {
        RottenTomatoesStatus.CERTIFIED_FRESH -> "Certified Fresh"
        RottenTomatoesStatus.FRESH -> "Fresh"
        RottenTomatoesStatus.ROTTEN -> "Rotten"
        RottenTomatoesStatus.VERIFIED_HOT -> "Verified Hot"
        RottenTomatoesStatus.HOT -> "Hot"
        RottenTomatoesStatus.STALE -> "Stale"
    }
}

/**
 * MDBList for each profile, as on the Android TV app: an OAuth device sign-in (`MDBLIST_CLIENT_ID`
 * when the app was built) kept as `mdblist.<slot>`, refreshed before it expires. MDBList's 401s
 * become [TrackingAuthException], so a token it refuses is refreshed once, and a refresh it
 * refuses signs the profile out.
 */
internal class MdbListLink(
    client: MdbListAccountClient,
    available: Boolean,
    secrets: DeviceSecrets,
    private val clock: () -> Long,
    profileIdOf: (Int) -> String?
) : AccountLink<MdbListAccountClient>(client, "mdblist", "MDBList", available, secrets, clock, profileIdOf) {
    /** A minute, as the Android TV and desktop apps: MDBList's access tokens are short-lived. */
    override val refreshMarginSec: Long = 60L

    override suspend fun startAuth(): DeviceCode = mdb { client.startDeviceAuth() }.let {
        DeviceCode(it.userCode, it.verificationUrl, it.deviceCode, it.intervalSec, it.expiresInSec.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    override suspend fun poll(code: DeviceCode): TokenPoll = when (val poll = mdb { client.pollDeviceAuth(code.deviceCode, clock()) }) {
        MdbListPoll.Pending -> TokenPoll.Pending
        MdbListPoll.SlowDown -> TokenPoll.SlowDown
        MdbListPoll.Expired -> TokenPoll.Expired
        MdbListPoll.Denied -> TokenPoll.Denied
        is MdbListPoll.Authorized -> TokenPoll.Success(TrackingTokens(poll.accessToken, poll.refreshToken, poll.expiresAt / 1000))
    }

    override suspend fun userName(tokens: TrackingTokens): String =
        call(tokens) { auth -> client.user(auth) }.let { it.name ?: "MDBList user ${it.id}" }

    override suspend fun refresh(tokens: TrackingTokens): TrackingTokens {
        val account = MdbListAccount(0, accessToken = tokens.accessToken, refreshToken = tokens.refreshToken, expiresAt = (tokens.expiresAtEpochSec ?: 0L) * 1000)
        val fresh = mdb { client.refresh(account, clock()) }
        return TrackingTokens(fresh.accessToken ?: tokens.accessToken, fresh.refreshToken, fresh.expiresAt / 1000)
    }

    override suspend fun revoke(tokens: TrackingTokens) = client.revoke(MdbListAccount(0, refreshToken = tokens.refreshToken))

    /** [block] with [tokens] as MDBList takes them. */
    suspend fun <T> call(tokens: TrackingTokens, block: suspend (MdbListAuth) -> T): T = mdb { block(MdbListAuth.Bearer(tokens.accessToken)) }

    private suspend fun <T> mdb(block: suspend () -> T): T = try {
        block()
    } catch (e: MdbListException) {
        if (e.status == 401) throw TrackingAuthException("MDBList signed this profile out") else throw e
    }
}

/**
 * The open profile's MDBList watchlist and lists with their titles, as last read, for Home's rows
 * and the detail page's buttons. Changes made here edit it at once, so it needn't be read again.
 * Only its own static lists can be changed from here (dynamic, external and liked lists are
 * MDBList's to fill).
 */
internal class MdbListShelf(
    val watchlist: List<MdbListItem>,
    val lists: List<Pair<MdbListList, List<MdbListItem>>>
) {
    fun membership(item: MdbListItem) = ListMembership(
        watchlisted = watchlist.any { it.matches(item) },
        lists = lists.filter { (list, _) -> list.writable }.map { (list, items) -> ListChoice(list.id, list.name, items.any { it.matches(item) }) }
    )

    fun list(id: Long): MdbListList? = lists.firstOrNull { (list, _) -> list.id == id && list.writable }?.first

    fun withWatchlisted(item: MdbListItem, on: Boolean) = MdbListShelf(watchlist.toggled(item, on), lists)

    fun withListed(id: Long, item: MdbListItem, on: Boolean) =
        MdbListShelf(watchlist, lists.map { (list, items) -> if (list.id == id && list.writable) list to items.toggled(item, on) else list to items })

    private fun List<MdbListItem>.toggled(item: MdbListItem, on: Boolean): List<MdbListItem> {
        val rest = filterNot { it.matches(item) }
        return if (on) listOf(item) + rest else rest
    }
}
