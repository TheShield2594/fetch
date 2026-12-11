package com.fetch.tv.updater

import com.fetch.tv.BuildConfig
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.data.remote.api.GitHubReleaseApi
import com.fetch.tv.updater.model.AppUpdate
import javax.inject.Inject
import javax.inject.Singleton

internal class NoEligibleUpdateException(channel: UpdateChannel) :
    IllegalStateException("No compatible APK release found for ${channel.storedValue} channel")

@Singleton
class UpdateRepository @Inject constructor(
    private val gitHubReleaseApi: GitHubReleaseApi
) {

    /**
     * The release notes of the version installed now (#902), from its release, tagged
     * v<versionName>. Blank notes come back as an empty string.
     */
    suspend fun installedReleaseNotes(versionName: String = BuildConfig.VERSION_NAME): Result<String> = runSuspendCatching {
        val response = gitHubReleaseApi.getReleaseByTag(
            owner = BuildConfig.GITHUB_OWNER,
            repo = BuildConfig.GITHUB_REPO,
            tag = installedReleaseTag(versionName)
        )
        if (!response.isSuccessful) error("GitHub API error: ${response.code()}")
        response.body()?.body.orEmpty()
    }

    suspend fun getLatestUpdate(channel: UpdateChannel): Result<AppUpdate> {
        return runSuspendCatching {
            val owner = BuildConfig.GITHUB_OWNER
            val repo = BuildConfig.GITHUB_REPO

            val releases = when (channel) {
                UpdateChannel.STABLE -> {
                    val response = gitHubReleaseApi.getLatestRelease(owner = owner, repo = repo)
                    if (!response.isSuccessful) {
                        error("GitHub API error: ${response.code()}")
                    }
                    listOf(response.body() ?: error("Empty GitHub release response"))
                }
                UpdateChannel.BETA -> {
                    val response = gitHubReleaseApi.getReleases(owner = owner, repo = repo)
                    if (!response.isSuccessful) {
                        error("GitHub API error: ${response.code()}")
                    }
                    response.body() ?: error("Empty GitHub release response")
                }
            }
            val releaseWithAsset = ReleaseSelector
                .eligibleReleases(releases, channel)
                .firstNotNullOfOrNull { release ->
                    AbiSelector.chooseBestApkAsset(release.assets)?.let { asset ->
                        release to asset
                    }
                }
                ?: throw NoEligibleUpdateException(channel)
            val (dto, asset) = releaseWithAsset

            val tag = dto.tagName?.takeIf { it.isNotBlank() }
                ?: dto.name?.takeIf { it.isNotBlank() }
                ?: error("Release has no tag/name")

            AppUpdate(
                tag = tag,
                title = dto.name?.takeIf { it.isNotBlank() } ?: tag,
                notes = dto.body.orEmpty(),
                assetName = asset.name,
                assetUrl = asset.browserDownloadUrl,
                assetSizeBytes = asset.size,
                assetSha256 = normalizeSha256(asset.digest)
            )
        }
    }
}

/** The release tag of [versionName]: releases are tagged v<versionName> (see release.yml). */
internal fun installedReleaseTag(versionName: String): String = "v" + VersionUtils.normalize(versionName)
