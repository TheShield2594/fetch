package com.fetch.tv.kit

import com.fetch.tv.core.addon.AddonUrls
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.create
import com.fetch.tv.domain.model.Addon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** A request in flight; cancel it when its screen goes away. (Not "Cancellable": Combine has one.) */
class FetchRequest internal constructor(private val job: Job) {
    fun cancel() = job.cancel()
}

/**
 * What the Apple TV app calls into. Each call takes a completion that runs on the main queue
 * with either a result or an error message, never both; a cancelled call doesn't complete.
 * Callbacks rather than suspend functions: they are plain closures in Swift, with no Kotlin
 * coroutine types in the header (SKIE, which would bridge those, lags new Kotlin releases).
 * Swift wraps them in `async` functions with `withCheckedThrowingContinuation`.
 */
class FetchKit internal constructor(
    private val addons: AddonClient,
    private val scope: CoroutineScope
) {
    constructor() : this(AddonClient.create(), MainScope())

    private val installed = mutableMapOf<String, Addon>()

    /** Fetches the manifest at [link] (`https://…` or `stremio://…`) and keeps the addon. */
    fun install(link: String, completion: (AddonSummary?, String?) -> Unit): FetchRequest = run(completion) {
        val addon = addons.fetchAddon(link)
        installed[addon.id] = addon
        addon.toSummary(manifestUrl = AddonUrls.manifest(addon.baseUrl))
    }

    /** Forgets an installed addon. */
    fun uninstall(addonId: String) {
        installed.remove(addonId)
    }

    /** One page of [catalog]; [skip] is how many titles earlier pages held. */
    fun catalog(catalog: CatalogSummary, skip: Int, completion: (List<MetaSummary>?, String?) -> Unit): FetchRequest = run(completion) {
        val addon = installed[catalog.addonId] ?: error("That addon isn't installed")
        val descriptor = addon.catalogs.firstOrNull { it.apiType == catalog.type && it.id == catalog.id }
            ?: error("${addon.displayName} no longer has the catalog ${catalog.name}")
        addons.catalog(addon, descriptor, skip = skip).map { it.toSummary() }
    }

    /** Cancels everything in flight; the kit can't be used afterwards. */
    fun close() = scope.cancel()

    private fun <T : Any> run(completion: (T?, String?) -> Unit, block: suspend () -> T): FetchRequest =
        FetchRequest(scope.launch {
            val result = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                completion(null, e.message ?: "Something went wrong")
                return@launch
            }
            completion(result, null)
        })
}

/** Defaults the app starts from. */
object FetchDefaults {
    /** Cinemeta, which the app installs when nothing is installed yet. */
    val cinemetaManifest: String = "https://v3-cinemeta.strem.io/manifest.json"
}
