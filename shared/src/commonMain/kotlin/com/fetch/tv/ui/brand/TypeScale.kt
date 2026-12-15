package com.fetch.tv.ui.brand

/**
 * Fetch's type scale, for every client, in Material's fifteen role names (the TV's and the
 * desktop's Material 3 both use them). Plain numbers, since :shared has no UI toolkit: each
 * client wraps them in its own TextStyle with its own font family.
 *
 * The voice is the TV's "title card": display sizes are Medium, not heavy, so a title over
 * artwork reads like a film's opening card rather than a block headline. Nothing is below 12:
 * that is the floor for badges and chips, and anything read as a sentence is 14 or more.
 */
object TypeScale {
    /** One role: size and line height in sp, weight on the 100–900 scale, tracking in sp. */
    data class Role(val size: Float, val lineHeight: Float, val weight: Int, val letterSpacing: Float = 0f)

    private const val MEDIUM = 500
    private const val SEMIBOLD = 600
    private const val REGULAR = 400

    val displayLarge = Role(48f, 52f, MEDIUM, -1f)
    val displayMedium = Role(36f, 42f, MEDIUM, -0.5f)
    val displaySmall = Role(32f, 38f, MEDIUM, -0.5f)
    val headlineLarge = Role(28f, 34f, SEMIBOLD, -0.25f)
    val headlineMedium = Role(24f, 30f, SEMIBOLD)
    val headlineSmall = Role(20f, 26f, SEMIBOLD)
    val titleLarge = Role(20f, 28f, MEDIUM)
    val titleMedium = Role(16f, 24f, MEDIUM)
    val titleSmall = Role(14f, 20f, MEDIUM)
    val bodyLarge = Role(16f, 24f, REGULAR)
    val bodyMedium = Role(14f, 20f, REGULAR)
    val bodySmall = Role(14f, 20f, REGULAR)
    val labelLarge = Role(14f, 20f, MEDIUM)
    val labelMedium = Role(14f, 20f, MEDIUM)
    val labelSmall = Role(12f, 16f, MEDIUM, 0.2f)

    /** Every role, for checks that hold across the scale (the 12sp floor). */
    val all: List<Role> = listOf(
        displayLarge, displayMedium, displaySmall, headlineLarge, headlineMedium, headlineSmall,
        titleLarge, titleMedium, titleSmall, bodyLarge, bodyMedium, bodySmall,
        labelLarge, labelMedium, labelSmall,
    )
}
