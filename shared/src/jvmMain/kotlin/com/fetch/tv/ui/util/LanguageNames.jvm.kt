package com.fetch.tv.ui.util

import java.util.Locale

internal actual fun localeDisplayName(bcp47: String): String? = try {
    val locale = Locale.forLanguageTag(bcp47)
    if (locale.country.isNotEmpty()) {
        val displayName = locale.getDisplayName(Locale.getDefault())
        // Locale.forLanguageTag("es-419") returns country="419" which Android may not resolve
        if (displayName.contains("419")) {
            val langName = locale.getDisplayLanguage(Locale.getDefault())
                .replaceFirstChar { it.uppercase() }
            "$langName (Latinoamérica)"
        } else {
            displayName
        }
    } else {
        locale.getDisplayLanguage(Locale.getDefault())
    }
} catch (_: Exception) {
    null
}
