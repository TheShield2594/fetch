package com.fetch.tv.ui.components

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * True while the active profile is a Simple profile ([com.fetch.tv.domain.model.UserProfile.isSimple]):
 * Back from the player goes Home, and spec lines read in plain words (see [LocalPlainSpecLines]).
 */
val LocalSimpleProfile = staticCompositionLocalOf { false }
