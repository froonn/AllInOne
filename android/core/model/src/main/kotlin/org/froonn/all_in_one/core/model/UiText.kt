package org.froonn.all_in_one.core.model

/**
 * Platform-independent localized text representation so ViewModels and FeaturePlugins
 * never cache stale translated strings across runtime locale changes.
 */
sealed interface UiText {
    data class Plain(val value: String) : UiText
    data class Res(val resId: Int, val args: List<Any> = emptyList()) : UiText
    data class Plural(val resId: Int, val quantity: Int, val args: List<Any> = emptyList()) : UiText
    data class Composite(val parts: List<UiText>, val separator: String = "") : UiText
}
