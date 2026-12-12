package com.fetch.tv.ui.screens

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * What a screen (or one part of it) has to show: still loading, failed, or its content (#1443).
 *
 * In place of separate `isLoading`, `error` and content fields, which allow combinations no
 * screen means (loading with an error and stale content) and leave each screen to decide what
 * to draw for them. A `when` over this is exhaustive, so every screen draws all three.
 *
 * A screen that keeps its content on screen while it loads again says so with
 * [Content.refreshing] rather than going back to [Loading].
 *
 * Retrying is the view model's own call (`retry()`), not a lambda held here: a lambda in the
 * state makes two otherwise equal states unequal, so every emission would recompose.
 */
sealed interface ScreenState<out T> {
    data object Loading : ScreenState<Nothing>

    /** Nothing to show, and why. [canRetry] is false where asking again can't help. */
    data class Error(val message: ScreenMessage, val canRetry: Boolean = true) : ScreenState<Nothing>

    /** The content, and whether a reload is running behind it. */
    data class Content<out T>(val value: T, val refreshing: Boolean = false) : ScreenState<T>
}

/** The content, or null while loading or after a failure. */
val <T> ScreenState<T>.contentOrNull: T?
    get() = (this as? ScreenState.Content<T>)?.value

/**
 * What an [ScreenState.Error] says. Our own wording is a string resource, which the screen
 * looks up when it draws, so the message follows a language change made while the app was
 * running. [Text] is for words that come from elsewhere, such as a server's own message.
 */
sealed interface ScreenMessage {
    data class Resource(@StringRes val id: Int) : ScreenMessage
    data class Text(val text: String) : ScreenMessage
}

/** The message in the current language. */
@Composable
fun ScreenMessage.text(): String = when (this) {
    is ScreenMessage.Resource -> stringResource(id)
    is ScreenMessage.Text -> text
}
