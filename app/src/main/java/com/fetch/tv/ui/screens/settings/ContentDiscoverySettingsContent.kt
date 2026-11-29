@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.fetch.tv.R
import com.fetch.tv.ui.theme.FetchTheme

/**
 * Settings › Content & discovery: media servers and hidden titles, each a drill-in under the page
 * (#896). A server opens one more level down, under Media servers.
 */
@Composable
internal fun ContentDiscoverySettingsContent(
    initialFocusRequester: FocusRequester?,
    serversViewModel: MediaServersViewModel = hiltViewModel()
) {
    val drillIn = rememberSettingsDrillInState()
    val serversListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val serversTitle = stringResource(R.string.settings_media_servers)
    val hiddenTitle = stringResource(R.string.hidden_titles_not_interested_title)
    SettingsDrillInHost(
        state = drillIn,
        rootTitle = stringResource(R.string.settings_content_discovery),
        titleFor = { key ->
            when (key) {
                SERVERS_PAGE -> serversTitle
                HIDDEN_TITLES_PAGE -> hiddenTitle
                // A server is always the deepest level, so its name is its own page title only.
                else -> ""
            }
        },
        entryFocusRequester = initialFocusRequester
    ) { page, focusRequester ->
        when (page) {
            null -> ContentDiscoveryHub(
                initialFocusRequester = focusRequester,
                serverCount = serversViewModel.uiState.collectAsStateWithLifecycle().value.connections.size
            )
            HIDDEN_TITLES_PAGE -> HiddenTitlesSettingsContent(
                initialFocusRequester = focusRequester ?: remember { FocusRequester() }
            )
            SERVERS_PAGE -> MediaServersSettingsContent(
                initialFocusRequester = focusRequester,
                onOpenServer = { id -> drillIn.open(id) },
                listState = serversListState
            )
            else -> MediaServerSettingsContent(
                connectionId = page,
                initialFocusRequester = focusRequester,
                // Another server from this one: a sibling under Media servers, not a level below.
                onOpenServer = { id -> drillIn.showOnly(listOf(SERVERS_PAGE, id)) },
                onBack = { drillIn.back() }
            )
        }
    }
}

@Composable
private fun ContentDiscoveryHub(
    initialFocusRequester: FocusRequester?,
    serverCount: Int
) {
    SettingsPage(
        title = stringResource(R.string.settings_content_discovery),
        subtitle = stringResource(R.string.settings_content_discovery_servers_subtitle),
        initialFocusRequester = initialFocusRequester
    ) {
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsDrillInRow(
                key = SERVERS_PAGE,
                title = stringResource(R.string.settings_media_servers),
                subtitle = stringResource(R.string.settings_media_servers_subtitle),
                summary = if (serverCount == 0) {
                    stringResource(R.string.settings_media_servers_none)
                } else {
                    pluralStringResource(R.plurals.settings_media_servers_count, serverCount, serverCount)
                },
                icon = Icons.Default.Dns
            )
        }
        HiddenTitlesSettingsGroup(hiddenTitlesKey = HIDDEN_TITLES_PAGE)
    }
}

internal const val SERVERS_PAGE = "servers"
// Never a server connection id: those are generated with a "c" prefix.
internal const val HIDDEN_TITLES_PAGE = "hidden_titles"
