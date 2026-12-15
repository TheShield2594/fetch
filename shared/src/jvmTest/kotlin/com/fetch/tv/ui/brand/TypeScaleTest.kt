package com.fetch.tv.ui.brand

import org.junit.Assert.assertTrue
import org.junit.Test

class TypeScaleTest {
    @Test
    fun `nothing is set below 12sp`() {
        TypeScale.all.forEach { assertTrue("$it", it.size >= 12f) }
    }

    @Test
    fun `display is the title-card voice, never heavier than Medium`() {
        listOf(TypeScale.displayLarge, TypeScale.displayMedium, TypeScale.displaySmall)
            .forEach { assertTrue("$it", it.weight <= 500) }
    }

    @Test
    fun `lines are never tighter than the type`() {
        TypeScale.all.forEach { assertTrue("$it", it.lineHeight >= it.size) }
    }
}
