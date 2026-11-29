@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.theme.FetchTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.components.ProfileAvatarCircle

@Composable
internal fun ProfileSettingsContent(
    onManageProfiles: () -> Unit,
    onOpenStats: () -> Unit,
    initialFocusRequester: FocusRequester? = null,
    viewModel: ProfileSettingsViewModel = hiltViewModel()
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val avatarImageUrls by viewModel.avatarImageUrls.collectAsStateWithLifecycle()
    val rememberLastProfileEnabled by viewModel.rememberLastProfileEnabled.collectAsStateWithLifecycle()
    val lockUnrestrictedProfiles by viewModel.lockUnrestrictedProfiles.collectAsStateWithLifecycle()
    val parentPinSet by viewModel.parentPinSet.collectAsStateWithLifecycle()
    val parentalGate = com.fetch.tv.ui.screens.profile.LocalParentalGate.current
    val mainProfileName = profiles.firstOrNull { it.isPrimary }?.name.orEmpty()
    // Every profile opens this page for its own stats; only the main profile manages profiles.
    val isPrimaryProfile by viewModel.isPrimaryProfileActive.collectAsStateWithLifecycle()
    val initialFocusModifier = if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier

    // Scrolls, so the rows under the avatars stay reachable when they wrap onto more lines.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.profile_title),
            subtitle = stringResource(if (isPrimaryProfile) R.string.profile_subtitle else R.string.profile_subtitle_secondary)
        )
        if (!isPrimaryProfile) {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                SettingsActionRow(
                    title = stringResource(R.string.stats_title),
                    subtitle = stringResource(R.string.profile_stats_row_subtitle),
                    onClick = onOpenStats,
                    modifier = initialFocusModifier
                )
            }
        } else {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                // Shown, not focused: every change to a profile happens in Manage Profiles. The
                // avatars wrap onto more lines rather than scroll, since a strip that can't take
                // focus can't be scrolled with a remote (#901).
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
                ) {
                    profiles.forEach { profile ->
                        Column(
                            modifier = Modifier.width(88.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
                        ) {
                            ProfileAvatarCircle(
                                name = profile.name,
                                colorHex = profile.avatarColorHex,
                                size = 56.dp,
                                avatarImageUrl = avatarImageUrls[profile.id]
                            )
                            Text(
                                text = profile.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = FetchTheme.colors.TextSecondary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                SettingsActionRow(
                    title = stringResource(R.string.profile_manage_button),
                    subtitle = stringResource(R.string.profile_manage_row_subtitle),
                    onClick = onManageProfiles,
                    modifier = initialFocusModifier
                )
                // Stats lives here rather than in the Library header, which had run out of room.
                SettingsActionRow(
                    title = stringResource(R.string.stats_title),
                    subtitle = stringResource(R.string.profile_stats_row_subtitle),
                    onClick = onOpenStats
                )
            }
            SettingsGroupCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.profile_section_startup)
            ) {
                SettingsToggleRow(
                    title = stringResource(R.string.profile_remember_last_profile),
                    subtitle = stringResource(R.string.profile_remember_last_profile_subtitle),
                    checked = rememberLastProfileEnabled,
                    onToggle = { viewModel.setRememberLastProfileEnabled(!rememberLastProfileEnabled) }
                )
                SettingsToggleRow(
                    title = stringResource(R.string.parental_lock_profiles_title),
                    subtitle = stringResource(
                        if (parentPinSet) R.string.parental_lock_profiles_subtitle else R.string.parental_lock_profiles_needs_pin_go,
                        mainProfileName
                    ),
                    checked = lockUnrestrictedProfiles && parentPinSet,
                    onToggle = {
                        if (!parentPinSet) {
                            // The PIN is set in Manage profiles, so OK goes there instead of doing nothing.
                            onManageProfiles()
                        } else if (lockUnrestrictedProfiles) {
                            // Unlocking is the parent's call.
                            parentalGate.runParentGuarded { viewModel.setLockUnrestrictedProfiles(false) }
                        } else {
                            viewModel.setLockUnrestrictedProfiles(true)
                        }
                    }
                )
            }
        }
    }
}
