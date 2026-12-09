package com.fetch.tv.ui.help

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.help.HelpSessionController
import com.fetch.tv.core.help.HelpState
import com.fetch.tv.ui.theme.FetchMotion
import com.fetch.tv.ui.theme.FetchTheme

/**
 * "Sam is helping with this TV": shown at the top of every screen while a helper is connected
 * through Ask a helper, so nobody is surprised by a setting that changes on its own. Not
 * focusable; Stop is in Settings › Check everything, which the banner names.
 */
@Composable
fun HelperBanner(controller: HelpSessionController, modifier: Modifier = Modifier) {
    val state by controller.state.collectAsStateWithLifecycle()
    HelperBanner(state = state, modifier = modifier)
}

@Composable
internal fun HelperBanner(state: HelpState, modifier: Modifier = Modifier) {
    val connected = state as? HelpState.Connected
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = connected != null,
            enter = fadeIn(FetchMotion.enterTween()),
            exit = fadeOut(FetchMotion.exitTween())
        ) {
            val name = connected?.helperName.orEmpty()
            Row(
                modifier = Modifier
                    .padding(top = FetchTheme.spacing.md)
                    .background(FetchTheme.colors.Warning, RoundedCornerShape(FetchTheme.radii.md))
                    .padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.sm)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.SupportAgent,
                    contentDescription = null,
                    tint = FetchTheme.colors.Background,
                    modifier = Modifier.size(FetchTheme.sizes.icons.sm)
                )
                Text(
                    text = stringResource(R.string.help_banner, name),
                    style = FetchTheme.textStyles.titleStrong,
                    color = FetchTheme.colors.Background
                )
            }
        }
    }
}
