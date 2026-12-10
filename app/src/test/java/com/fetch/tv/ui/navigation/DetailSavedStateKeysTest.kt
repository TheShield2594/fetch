package com.fetch.tv.ui.navigation

import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Since Navigation 2.9 a back stack entry's saved state starts out holding the route's arguments.
 * The detail page's return-focus Ints once shared their keys with its String arguments, and every
 * detail page crashed as it opened (String cannot be cast to Integer). Keys stored as anything but
 * a String must not be a route argument's name.
 */
class DetailSavedStateKeysTest {

    private val detailArgumentNames: Set<String> =
        Regex("\\{([^}]+)\\}").findAll(Screen.Detail.route).map { it.groupValues[1] }.toSet()

    @Test
    fun `return focus keys are not detail route arguments`() {
        for (key in listOf(DETAIL_RETURN_FOCUS_SEASON_KEY, DETAIL_RETURN_FOCUS_EPISODE_KEY, "heroRestoreToken")) {
            assertFalse("$key is a detail route argument", key in detailArgumentNames)
        }
    }

    @Test
    fun `the route still has its return focus arguments`() {
        // The arguments themselves stay: a route can still ask for an episode to be focused.
        assert("returnFocusSeason" in detailArgumentNames)
        assert("returnFocusEpisode" in detailArgumentNames)
    }
}
