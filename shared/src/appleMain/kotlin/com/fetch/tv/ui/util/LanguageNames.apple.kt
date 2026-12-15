package com.fetch.tv.ui.util

import platform.Foundation.NSLocale
import platform.Foundation.canonicalLocaleIdentifierFromString
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.Foundation.languageCode
import platform.Foundation.localizedStringForLanguageCode
import platform.Foundation.localizedStringForLocaleIdentifier

// Foundation's names come from the system's CLDR data, so their wording can differ from the
// JVM's. The JVM actual is the code this replaced, unchanged.
internal actual fun localeDisplayName(bcp47: String): String? {
    val identifier = NSLocale.canonicalLocaleIdentifierFromString(bcp47)
    val locale = NSLocale(localeIdentifier = identifier)
    val current = NSLocale.currentLocale
    return if (locale.countryCode != null) {
        current.localizedStringForLocaleIdentifier(identifier)
    } else {
        current.localizedStringForLanguageCode(locale.languageCode)
    }
}
