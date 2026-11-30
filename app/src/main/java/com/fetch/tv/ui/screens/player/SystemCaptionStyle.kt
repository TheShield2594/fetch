package com.fetch.tv.ui.screens.player

import android.content.Context
import android.graphics.Color
import android.view.accessibility.CaptioningManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.fetch.tv.data.local.SubtitleStyleSettings
import kotlin.math.roundToInt

/**
 * The parts of the system caption style (Accessibility › Captions) the app's own subtitle style
 * has a counterpart for. A null field means the system leaves it to the app.
 */
internal data class SystemCaptionValues(
    val fontScale: Float,
    val foregroundColor: Int?,
    val backgroundColor: Int?,
    /** A [CaptioningManager.CaptionStyle] EDGE_TYPE_* value, or null when unspecified. */
    val edgeType: Int?,
    val edgeColor: Int?,
    val bold: Boolean
)

/**
 * Maps the system caption style onto [SubtitleStyleSettings], for the mpv engine, which has no
 * caption-style API of its own (#936). ExoPlayer's SubtitleView reads the system style directly.
 *
 * Text subtitles only: mpv runs with `sub-ass-override=no`, so ASS/SSA tracks keep their script's
 * own styling, exactly as they already do with the app's style.
 */
internal object SystemCaptionStyle {
    // CaptioningManager.CaptionStyle edge types, inlined so the mapping is testable off-device.
    private const val EDGE_TYPE_NONE = 0

    /** [style] with size, colours, edge and weight taken from [system]; position stays the app's. */
    fun apply(style: SubtitleStyleSettings, system: SystemCaptionValues): SubtitleStyleSettings {
        val outlineEnabled = when (system.edgeType) {
            null -> style.outlineEnabled
            EDGE_TYPE_NONE -> false
            // mpv draws one kind of edge: shadow, raised and depressed all read best as an outline.
            else -> true
        }
        return style.copy(
            size = (system.fontScale * 100f).roundToInt().coerceIn(MIN_SIZE_PERCENT, MAX_SIZE_PERCENT),
            textColor = system.foregroundColor ?: Color.WHITE,
            backgroundColor = system.backgroundColor ?: Color.TRANSPARENT,
            outlineEnabled = outlineEnabled,
            outlineColor = system.edgeColor ?: style.outlineColor,
            bold = system.bold
        )
    }

    /** The system values right now, or null when captions are off there (or the service is missing). */
    fun read(context: Context): SystemCaptionValues? {
        val captioning = context.getSystemService(Context.CAPTIONING_SERVICE) as? CaptioningManager
            ?: return null
        if (!captioning.isEnabled) return null
        val userStyle = captioning.userStyle
        return SystemCaptionValues(
            fontScale = captioning.fontScale,
            foregroundColor = userStyle.foregroundColor.takeIf { userStyle.hasForegroundColor() },
            backgroundColor = userStyle.backgroundColor.takeIf { userStyle.hasBackgroundColor() },
            edgeType = userStyle.edgeType.takeIf { userStyle.hasEdgeType() },
            edgeColor = userStyle.edgeColor.takeIf { userStyle.hasEdgeColor() },
            bold = userStyle.typeface?.isBold == true
        )
    }

    /** What mpv should draw: the system style when it applies (see [systemCaptionStyleApplies]), else [style]. */
    fun resolveForMpv(context: Context, style: SubtitleStyleSettings): SubtitleStyleSettings {
        // As on ExoPlayer: the HDR override wins over the system style (see systemCaptionStyleApplies).
        if (!style.useSystemCaptionStyle || style.hdrOverrideApplied) return style
        val system = runCatching { read(context) }.getOrNull() ?: return style
        return apply(style, system)
    }

    private const val MIN_SIZE_PERCENT = 50
    private const val MAX_SIZE_PERCENT = 300
}

/**
 * Calls [onChange] when the system caption settings change (on/off, style, font scale) and each
 * time the screen resumes, since they can change while the app is in the background (#936).
 */
@Composable
internal fun SystemCaptionStyleWatcher(onChange: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnChange by rememberUpdatedState(onChange)
    DisposableEffect(context, lifecycleOwner) {
        val captioning = context.getSystemService(Context.CAPTIONING_SERVICE) as? CaptioningManager
        val listener = object : CaptioningManager.CaptioningChangeListener() {
            override fun onEnabledChanged(enabled: Boolean) = latestOnChange()
            override fun onUserStyleChanged(userStyle: CaptioningManager.CaptionStyle) = latestOnChange()
            override fun onFontScaleChanged(fontScale: Float) = latestOnChange()
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) latestOnChange()
        }
        captioning?.addCaptioningChangeListener(listener)
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            captioning?.removeCaptioningChangeListener(listener)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
}
