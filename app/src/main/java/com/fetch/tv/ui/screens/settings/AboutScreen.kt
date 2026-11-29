@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.theme.FetchTheme

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.core.qr.QrCodeGenerator
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.updater.UpdateChannel
import com.fetch.tv.updater.UpdateViewModel
import com.fetch.tv.updater.ui.MarkdownTextDialog
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.BuildConfig
import com.fetch.tv.R
import com.fetch.tv.core.build.AppFeaturePolicy
import com.fetch.tv.ui.components.CrossfadingBrandWordmark

@Composable
fun AboutSettingsContent(
    onNavigateToLicensesAttributions: () -> Unit = {},
    initialFocusRequester: FocusRequester? = null,
    essentialMode: Boolean = false
) {
    val context = LocalContext.current
    val aboutScrollState = rememberScrollState()
    var showPrivacyPolicy by remember { mutableStateOf(false) }
    var showLinks by remember { mutableStateOf(false) }
    val channelName = if (AppFeaturePolicy.inAppUpdatesEnabled) {
        val updateViewModel: UpdateViewModel = hiltViewModel(context as ComponentActivity)
        val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()
        stringResource(
            when (updateState.updateChannel) {
                UpdateChannel.STABLE -> R.string.update_channel_stable
                UpdateChannel.BETA -> R.string.update_channel_beta
            }
        )
    } else {
        BuildConfig.BUILD_TYPE
    }
    var firstRowFocused by remember { mutableStateOf(false) }
    val firstRowModifier = Modifier.onFocusChanged { firstRowFocused = it.isFocused }
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val aboutBringIntoViewSpec = remember(aboutScrollState, defaultBringIntoViewSpec) {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        object : BringIntoViewSpec {
            override val scrollAnimationSpec = defaultBringIntoViewSpec.scrollAnimationSpec

            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                return if (firstRowFocused && offset + aboutScrollState.value + size <= containerSize) {
                    -aboutScrollState.value.toFloat()
                } else {
                    defaultBringIntoViewSpec.calculateScrollDistance(offset, size, containerSize)
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.about_title),
            subtitle = stringResource(R.string.about_subtitle)
        )

        SettingsGroupCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            title = null
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalBringIntoViewSpec provides aboutBringIntoViewSpec) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(aboutScrollState),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultBringIntoViewSpec) {
                            Spacer(modifier = Modifier.height(FetchTheme.spacing.xs))

                            CrossfadingBrandWordmark(
                                height = 40.dp,
                                contentDescription = stringResource(R.string.cd_fetch_logo)
                            )

                            // Build and device, so a problem report has what it needs (#902).
                            Text(
                                text = stringResource(
                                    R.string.about_build_info,
                                    BuildConfig.VERSION_NAME,
                                    BuildConfig.VERSION_CODE,
                                    channelName
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = FetchTheme.colors.TextSecondary,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = stringResource(
                                    R.string.about_device_info,
                                    deviceName(),
                                    Build.VERSION.RELEASE,
                                    Build.VERSION.SDK_INT
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = FetchTheme.colors.TextTertiary,
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(FetchTheme.spacing.xxs))

                            if (AppFeaturePolicy.inAppUpdatesEnabled) {
                                UpdateChannelSettings(initialFocusRequester, modifier = firstRowModifier, essentialMode = essentialMode)
                            }

                            SettingsActionRow(
                                title = stringResource(R.string.about_privacy_policy),
                                subtitle = stringResource(R.string.about_privacy_policy_read_sub),
                                modifier = if (!AppFeaturePolicy.inAppUpdatesEnabled) {
                                    firstRowModifier.then(
                                        if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester)
                                        else Modifier
                                    )
                                } else {
                                    Modifier
                                },
                                // Read on the TV: most TVs have no browser to open a link in.
                                onClick = { showPrivacyPolicy = true }
                            )

                            SettingsActionRow(
                                title = stringResource(R.string.about_links_title),
                                subtitle = stringResource(R.string.about_links_sub),
                                onClick = { showLinks = true }
                            )

                            SettingsActionRow(
                                title = stringResource(R.string.about_licenses_attributions),
                                subtitle = stringResource(R.string.about_licenses_attributions_subtitle),
                                trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                onClick = onNavigateToLicensesAttributions
                            )
                        }
                    }
                }
                SettingsVerticalScrollIndicators(state = aboutScrollState)
            }
        }
    }

    if (showPrivacyPolicy) {
        val resources = LocalResources.current
        val policy = remember(resources) {
            runCatching {
                resources.openRawResource(R.raw.privacy_policy).bufferedReader().use { it.readText() }
            }.getOrDefault("")
        }
        MarkdownTextDialog(
            title = stringResource(R.string.about_privacy_policy),
            subtitle = null,
            markdown = policy,
            onDismiss = { showPrivacyPolicy = false }
        )
    }
    if (showLinks) {
        AboutLinksDialog(onDismiss = { showLinks = false })
    }
}

/** "Google Chromecast" rather than "Google Google Chromecast" when the model already names the maker. */
private fun deviceName(): String {
    val manufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
    val model = Build.MODEL.orEmpty()
    return if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model".trim()
}

private const val SOURCE_URL = "https://github.com/TheShield2594/fetch"
private const val REPORT_URL = "https://github.com/TheShield2594/fetch/issues/new/choose"

/** The project's source and its problem form, as codes for a phone, since a TV has no browser (#902). */
@Composable
private fun AboutLinksDialog(onDismiss: () -> Unit) {
    val links = listOf(
        stringResource(R.string.about_link_source) to SOURCE_URL,
        stringResource(R.string.about_link_report) to REPORT_URL
    )
    val codes = remember { links.map { (_, url) -> QrCodeGenerator.generate(url, 320) } }
    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.about_links_title),
        subtitle = stringResource(R.string.about_links_sub)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg, Alignment.CenterHorizontally)
        ) {
            links.forEachIndexed { index, (label, url) ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
                ) {
                    // The code carries its own light quiet zone.
                    Box(modifier = Modifier.size(FetchTheme.sizes.settings.qrStandalone)) {
                        codes[index]?.let { bitmap ->
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = label,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Text(text = label, style = MaterialTheme.typography.bodyMedium, color = FetchTheme.colors.TextPrimary)
                    Text(
                        text = url.removePrefix("https://"),
                        style = MaterialTheme.typography.labelSmall,
                        color = FetchTheme.colors.TextTertiary
                    )
                }
            }
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(
                text = stringResource(R.string.action_close),
                onClick = onDismiss,
                primary = true
            )
        }
    }
}

