package org.froonn.all_in_one.core.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut

/**
 * Central motion switch. Currently disabled so screen switches are instant with zero flash;
 * flip [ENABLE_TRANSITIONS] to true later to re-enable tuned transitions across the app.
 */
object AppMotion {
    const val ENABLE_TRANSITIONS: Boolean = false

    fun navEnter(): EnterTransition =
        if (ENABLE_TRANSITIONS) fadeIn(animationSpec = tween(180)) else EnterTransition.None

    fun navExit(): ExitTransition =
        if (ENABLE_TRANSITIONS) fadeOut(animationSpec = tween(120)) else ExitTransition.None

    fun navPopEnter(): EnterTransition =
        if (ENABLE_TRANSITIONS) fadeIn(animationSpec = tween(180)) else EnterTransition.None

    fun navPopExit(): ExitTransition =
        if (ENABLE_TRANSITIONS) fadeOut(animationSpec = tween(120)) else ExitTransition.None
}
