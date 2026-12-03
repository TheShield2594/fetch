package com.fetch.tv.ui.components

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.tv.material3.Border
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.contentColorFor
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.fetch.tv.R
import com.fetch.tv.ui.theme.FetchMotion
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.util.isSelectKey

/**
 * Drop-in replacement for tv-material `Card` as the home rows configure it: one [shape] and
 * [containerColor] for every state, no glow and [focusedBorder] while focused or pressed
 * (`CardDefaults.border(focusedBorder = ...)`). While focused it grows to [focusedScale] and lifts
 * on a [focusedShadow]; both default to off.
 *
 * It draws the same layers in the same order as tv-material's `Surface` (z-index, border,
 * background, clip) and handles D-pad select, focus and semantics the same way. The difference is
 * where the focus animation is read: tv-material reads its animated z-index during composition,
 * so every focus change recomposes the old and the new card on each frame of that animation.
 * Here the same spring is only read while placing the card, so a focus change recomposes this
 * composable once.
 */
@Composable
fun LightweightCard(
    onClick: () -> Unit,
    shape: Shape,
    containerColor: Color,
    modifier: Modifier = Modifier,
    focusedBorder: Border = Border.None,
    restingBorder: Border = Border.None,
    focusedScale: Float = 1f,
    focusedShadow: Dp = 0.dp,
    /**
     * What TalkBack reads for the card. When set, it replaces whatever the card's artwork, logo and
     * title text would say, so a title is announced once rather than once per layer.
     */
    label: String? = null,
    /** Read after [label], such as "45% watched" from [cardProgressDescription]. */
    stateDescription: String? = null,
    /**
     * The card's options menu, the same one holding OK or pressing Menu opens. Exposed as the
     * accessibility long click, so TalkBack's "double-tap and hold" and its actions menu reach it.
     * The key handling stays with the caller; this only wires semantics.
     */
    onLongPress: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val longClickLabel = if (onLongPress != null) stringResource(R.string.cd_card_options) else null
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val zIndex = animateFloatAsState(
        targetValue = if (focused) FOCUSED_Z_INDEX else NON_FOCUSED_Z_INDEX,
        label = "zIndex"
    )
    // Reduced motion keeps the ring and drops the growth.
    val targetScale = if (FetchTheme.fullMotion) focusedScale else 1f
    // Read only in the draw layer below, so the lift animates without recomposing the card.
    // Holding OK presses the card in a little, as Apple TV does; reduced motion keeps it still.
    val pressScale = if (pressed && FetchTheme.fullMotion) PRESSED_SCALE else 1f
    val scale = animateFloatAsState(
        targetValue = (if (focused) targetScale else 1f) * pressScale,
        animationSpec = FetchMotion.focusSpring(),
        label = "cardScale"
    )
    val shadowPx = with(LocalDensity.current) { focusedShadow.toPx() }
    val border = if (focused || pressed) focusedBorder else restingBorder
    val coroutineScope = rememberCoroutineScope()
    val pressInteraction = remember { PressInteraction.Press(Offset.Zero) }
    // Set on this card's own OK key-down. A key-up without it (the press that closed a dialog
    // over Home, or that started on another card before focus moved) must not open the card.
    val selectDownSeen = remember { booleanArrayOf(false) }

    CompositionLocalProvider(LocalContentColor provides contentColorFor(containerColor)) {
        Box(
            modifier = modifier
                // A pointer remote's hover focuses the card and its click opens it (#665).
                .pointerClickable(onLongClick = onLongPress, onClick = onClick)
                .onFocusChanged {
                    if (!it.isFocused) selectDownSeen[0] = false
                    if (!it.isFocused && pressed) {
                        coroutineScope.launch {
                            interactionSource.emit(PressInteraction.Release(pressInteraction))
                        }
                    }
                }
                .onKeyEvent { keyEvent ->
                    val native = keyEvent.nativeKeyEvent
                    if (!isSelectKey(native.keyCode)) return@onKeyEvent false
                    when (native.action) {
                        AndroidKeyEvent.ACTION_DOWN -> if (native.repeatCount == 0) {
                            selectDownSeen[0] = true
                            coroutineScope.launch { interactionSource.emit(pressInteraction) }
                        }
                        AndroidKeyEvent.ACTION_UP -> {
                            coroutineScope.launch {
                                interactionSource.emit(PressInteraction.Release(pressInteraction))
                            }
                            val wasPressedHere = selectDownSeen[0]
                            selectDownSeen[0] = false
                            if (wasPressedHere && !native.isCanceled) onClick()
                        }
                    }
                    true
                }
                .focusable(interactionSource = interactionSource)
                .then(
                    if (label != null) {
                        Modifier.clearAndSetSemantics {
                            contentDescription = label
                            if (stateDescription != null) this.stateDescription = stateDescription
                            onClick {
                                onClick()
                                true
                            }
                            if (onLongPress != null) {
                                onLongClick(label = longClickLabel) {
                                    onLongPress()
                                    true
                                }
                            }
                        }
                    } else {
                        Modifier.semantics(mergeDescendants = true) {
                            onClick {
                                onClick()
                                true
                            }
                            if (onLongPress != null) {
                                onLongClick(label = longClickLabel) {
                                    onLongPress()
                                    true
                                }
                            }
                        }
                    }
                )
                .graphicsLayer {
                    val s = scale.value
                    scaleX = s
                    scaleY = s
                    if (shadowPx > 0f && targetScale > 1f) {
                        // The shadow grows with the lift, so a resting card has none to draw.
                        shadowElevation = shadowPx * ((s - 1f) / (targetScale - 1f)).coerceIn(0f, 1f)
                        this.shape = shape
                    }
                }
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        placeable.place(0, 0, zIndex = zIndex.value)
                    }
                }
                .then(if (border != Border.None) CardBorderElement(shape, border) else Modifier)
                .background(containerColor, shape)
                .graphicsLayer {
                    this.shape = shape
                    clip = true
                },
            propagateMinConstraints = true
        ) {
            Box(modifier = Modifier.graphicsLayer { alpha = 1f }) {
                Column(content = content)
            }
        }
    }
}

private const val FOCUSED_Z_INDEX = 0.5f
private const val NON_FOCUSED_Z_INDEX = 0f
/** How far a card presses in while OK is held, relative to its focused size (#819). */
private const val PRESSED_SCALE = 0.97f

// The shape a Border gets when none is passed; it means "use the card's shape".
private val DefaultBorderShape = Border(Border.None.border).shape

private class OutlineCache {
    private var outline: Outline? = null
    private var shape: Shape? = null
    private var size = Size.Unspecified
    private var layoutDirection: LayoutDirection? = null
    private var density: Density? = null

    fun get(shape: Shape, size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val cached = outline
        if (cached != null && shape == this.shape && size == this.size &&
            layoutDirection == this.layoutDirection && density == this.density
        ) {
            return cached
        }
        this.shape = shape
        this.size = size
        this.layoutDirection = layoutDirection
        this.density = density
        return shape.createOutline(size, layoutDirection, density).also { outline = it }
    }
}

private data class CardBorderElement(
    val shape: Shape,
    val border: Border
) : ModifierNodeElement<CardBorderNode>() {
    override fun create() = CardBorderNode(shape, border)

    override fun update(node: CardBorderNode) {
        node.shape = shape
        node.border = border
    }
}

private class CardBorderNode(
    var shape: Shape,
    var border: Border
) : DrawModifierNode, Modifier.Node() {
    private val outlineCache = OutlineCache()
    private var stroke: Stroke? = null

    override fun ContentDrawScope.draw() {
        drawContent()
        val borderShape = if (border.shape == DefaultBorderShape) shape else border.shape
        val strokeWidthPx = border.border.width.toPx()
        val outlineStroke = stroke?.takeIf { it.width == strokeWidthPx }
            ?: Stroke(width = strokeWidthPx, cap = StrokeCap.Round).also { stroke = it }
        inset(inset = -border.inset.toPx()) {
            drawOutline(
                outline = outlineCache.get(borderShape, size, layoutDirection, this),
                brush = border.border.brush,
                alpha = 1f,
                style = outlineStroke
            )
        }
    }
}
