package com.fetch.tv.data.youtube

import java.util.Locale

internal actual fun youTubeLanguageName(code: String): String =
    Locale.forLanguageTag(code).getDisplayName(Locale.getDefault())
