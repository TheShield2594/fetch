package com.fetch.tv.ui.components

import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.util.contentTextDirection

import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import com.fetch.tv.core.remote.RemoteKeyTargets
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.ui.screens.ambient.AmbientDialogEffect
import com.fetch.tv.ui.util.isSelectKey

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun FetchDialog(
    onDismiss: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    width: Dp = FetchTheme.components.dialog.width,
    titleTextAlign: TextAlign = TextAlign.Start,
    suppressFirstKeyUp: Boolean = true,
    usePlatformDefaultWidth: Boolean = true,
    containerBrush: Brush? = null,
    containerBorderColor: Color? = null,
    containerBorderWidth: Dp = FetchTheme.spacing.hairline,
    containerCornerRadius: Dp = FetchTheme.components.dialog.cornerRadius,
    contentPadding: Dp = FetchTheme.components.dialog.contentPadding,
    contentSpacing: Dp = FetchTheme.spacing.lg,
    // Scroll the content when it outgrows the height cap, so focus can reach clipped controls.
    // Off by default: content that holds an unbounded lazy list or weighted children can't scroll.
    scrollable: Boolean = false,
    backgroundContent: @Composable BoxScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    var isReady by remember { mutableStateOf(!suppressFirstKeyUp) }
    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp.dp - FetchTheme.spacing.xxxl).coerceAtLeast(320.dp)
    val containerShape = RoundedCornerShape(containerCornerRadius)
    val backgroundModifier = if (containerBrush == null) {
        Modifier.background(FetchTheme.colors.BackgroundElevated, containerShape)
    } else {
        Modifier.background(containerBrush, containerShape)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = usePlatformDefaultWidth)
    ) {
        AmbientDialogEffect(onDismiss)
        // Phone-remote keys and text reach this window while it is open (#901).
        val dialogView = LocalView.current
        DisposableEffect(dialogView) {
            RemoteKeyTargets.push(dialogView)
            onDispose { RemoteKeyTargets.remove(dialogView) }
        }
        Box(
            modifier = Modifier
                .width(width)
                .heightIn(max = maxDialogHeight)
                .clip(containerShape)
                .then(backgroundModifier)
                .border(
                    containerBorderWidth,
                    containerBorderColor ?: FetchTheme.colors.Border,
                    containerShape
                )
                // Ahead of the first-key-up guard, so callers observing keys see every press.
                .then(modifier)
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    if (isSelectKey(native.keyCode) || native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        if (native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0) {
                            isReady = true
                        }
                        if (!isReady) {
                            return@onPreviewKeyEvent true
                        }
                    }
                    false
                }
        ) {
            backgroundContent()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(contentSpacing)
            ) {
                if (title.isNotBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge.copy(
                            textDirection = title.contentTextDirection()
                        ),
                        color = FetchTheme.colors.TextPrimary,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = titleTextAlign,
                        // Titles often carry a media or profile name, so let them wrap rather than cut off.
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = FetchTheme.colors.TextSecondary
                    )
                }

                content()
            }
        }
    }
}

