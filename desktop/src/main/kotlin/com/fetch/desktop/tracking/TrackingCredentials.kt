package com.fetch.desktop.tracking

import com.fetch.tv.data.mal.MalClient
import com.fetch.tv.data.tracking.SimklClient
import com.fetch.tv.data.tracking.SimklConfig
import com.fetch.tv.data.tracking.TraktClient
import com.fetch.tv.data.tracking.TraktConfig
import java.util.Properties

/**
 * The app's Trakt, Simkl, AniList and MyAnimeList API credentials. A blank value means that service is not configured
 * for this build, and its sign-in should be hidden.
 */
data class TrackingCredentials(
    val traktClientId: String,
    val traktClientSecret: String,
    val simklClientId: String,
    val simklAppName: String = DEFAULT_SIMKL_APP_NAME,
    /** The redirect URI registered for the Trakt app; a token refresh must send the same one. */
    val traktRedirectUri: String = DEFAULT_TRAKT_REDIRECT_URI,
    /** AniList's client id: its sign-in shows a token to paste, so there is no secret or redirect. */
    val aniListClientId: String = "",
    val malClientId: String = "",
    /** The callback page registered for the MyAnimeList app, which shows its code to paste. */
    val malRedirectUri: String = MalClient.DEFAULT_REDIRECT_URI,
) {
    /**
     * Trakt needs only the client id, as on the TV app: it no longer issues a client secret to
     * new apps, so [traktClientSecret] is blank for those and sent only by older apps that have one.
     */
    val traktAvailable: Boolean get() = traktClientId.isNotBlank()

    /** The Trakt registration as the shared [TraktClient] takes it. */
    val trakt: TraktConfig get() = TraktConfig(traktClientId, traktClientSecret, traktRedirectUri)

    /** Simkl's PIN flow needs only the client id. */
    val simklAvailable: Boolean get() = simklClientId.isNotBlank()

    /** The Simkl registration as the shared [SimklClient] takes it. */
    val simkl: SimklConfig get() = SimklConfig(simklClientId, simklAppName)

    companion object {
        private const val DEFAULT_SIMKL_APP_NAME = SimklConfig.DEFAULT_APP_NAME

        /** What Trakt apps registered before https redirects were required use, and the TV app's default. */
        const val DEFAULT_TRAKT_REDIRECT_URI = TraktConfig.DEFAULT_REDIRECT_URI

        /**
         * Reads `/fetch-desktop.properties` from the classpath, falling back to the environment
         * variables `TRAKT_CLIENT_ID`, `TRAKT_CLIENT_SECRET`, `TRAKT_REDIRECT_URI`, `SIMKL_CLIENT_ID`,
         * `SIMKL_APP_NAME`, `ANILIST_CLIENT_ID`, `MAL_CLIENT_ID` and `MAL_REDIRECT_URI`.
         */
        fun load(): TrackingCredentials {
            val props = Properties()
            runCatching {
                TrackingCredentials::class.java.getResourceAsStream("/fetch-desktop.properties")?.use(props::load)
            }
            return from(props, System::getenv)
        }

        /** [load] with its sources injected, for tests. */
        internal fun from(props: Properties, env: (String) -> String?): TrackingCredentials {
            fun value(key: String, envKey: String): String =
                props.getProperty(key).usable() ?: env(envKey).usable() ?: ""
            return TrackingCredentials(
                traktClientId = value("traktClientId", "TRAKT_CLIENT_ID"),
                traktClientSecret = value("traktClientSecret", "TRAKT_CLIENT_SECRET"),
                simklClientId = value("simklClientId", "SIMKL_CLIENT_ID"),
                simklAppName = value("simklAppName", "SIMKL_APP_NAME").ifBlank { DEFAULT_SIMKL_APP_NAME },
                traktRedirectUri = value("traktRedirectUri", "TRAKT_REDIRECT_URI").ifBlank { DEFAULT_TRAKT_REDIRECT_URI },
                aniListClientId = value("anilistClientId", "ANILIST_CLIENT_ID"),
                malClientId = value("malClientId", "MAL_CLIENT_ID"),
                malRedirectUri = value("malRedirectUri", "MAL_REDIRECT_URI").ifBlank { MalClient.DEFAULT_REDIRECT_URI },
            )
        }

        /** Blank values, and unexpanded `${placeholder}`s from resource filtering, count as missing. */
        private fun String?.usable(): String? = this?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("$") }
    }
}
