package com.fetch.tv.data.youtube

import platform.Foundation.NSLocale
import platform.Foundation.canonicalLocaleIdentifierFromString
import platform.Foundation.currentLocale
import platform.Foundation.localizedStringForLocaleIdentifier

internal actual fun youTubeLanguageName(code: String): String =
    NSLocale.currentLocale.localizedStringForLocaleIdentifier(NSLocale.canonicalLocaleIdentifierFromString(code)).orEmpty()
