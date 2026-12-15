package com.fetch.tv.ui.brand

import kotlin.test.Test
import kotlin.test.assertTrue

class TypeScaleTest {
    @Test
    fun `nothing is set below 12sp`() {
        TypeScale.all.forEach { assertTrue(it.size >= 12f, "$it") }
    }

    @Test
    fun `display is the title-card voice - never heavier than Medium`() {
        listOf(TypeScale.displayLarge, TypeScale.displayMedium, TypeScale.displaySmall)
            .forEach { assertTrue(it.weight <= 500, "$it") }
    }

    @Test
    fun `lines are never tighter than the type`() {
        TypeScale.all.forEach { assertTrue(it.lineHeight >= it.size, "$it") }
    }
}
