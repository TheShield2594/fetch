package com.fetch.tv.domain.settings

/**
 * What a settings row tells the preview panel beside the list about itself when it takes focus
 * (#898). Both apps' row components report this, so a page needs no code of its own for the panel
 * to show its rows.
 */
data class SettingsPreviewSource(
    val title: String,
    /** The row's explanation, shown in full in the panel however short the row cuts it. */
    val description: String? = null,
    /** The row's value as the row shows it, such as "120%" or a picked option's name. */
    val value: String? = null,
    /** For an on/off row, whether it is on. */
    val checked: Boolean? = null
)

/** A row's default, where the panel can tell what it is. */
sealed interface SettingsPreviewDefault {
    /** An on/off row's default. */
    data class Switch(val on: Boolean) : SettingsPreviewDefault

    /** The default of a row with a value, in the row's own words. */
    data class Value(val text: String) : SettingsPreviewDefault
}

/** What the panel shows for the focused row. */
data class SettingsRowPreview(
    val title: String,
    val description: String?,
    val default: SettingsPreviewDefault?,
    /** The profile has moved the row off its default. */
    val changed: Boolean
)

object SettingsPreviews {
    /**
     * The panel's content for [source]. [tracked] says whether the app knows the row's default
     * (it compares the row against it for "changed from default"), and [changed] whether it differs.
     *
     * The default is known for an on/off row the app tracks: the opposite of its state when
     * changed, its state otherwise. A row with a value shows that value as its default while it is
     * unchanged; once changed, the panel says so without guessing what the default was.
     */
    fun row(source: SettingsPreviewSource, tracked: Boolean, changed: Boolean): SettingsRowPreview {
        val isChanged = tracked && changed
        val default = when {
            !tracked -> null
            source.checked != null -> SettingsPreviewDefault.Switch(if (isChanged) !source.checked else source.checked)
            !isChanged -> source.value?.takeIf { it.isNotBlank() }?.let { SettingsPreviewDefault.Value(it) }
            else -> null
        }
        return SettingsRowPreview(
            title = source.title,
            description = source.description?.takeIf { it.isNotBlank() },
            default = default,
            changed = isChanged
        )
    }

    /**
     * The catalogue key of the row titled [title] on [page], given each key's title on this app
     * ([titleOf]); null for a row the catalogue doesn't list.
     */
    fun keyOf(
        platform: SettingsPlatform,
        page: SettingsPageId,
        title: String,
        titleOf: (String) -> String?
    ): String? = SettingsCatalog.rows(platform, page).firstOrNull { titleOf(it.key) == title }?.key
}
