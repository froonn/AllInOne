package org.froonn.all_in_one.core.model

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val amoledBlack: Boolean = false,
    val hiddenFeatureIds: Set<String> = emptySet(),
    val featureOrder: List<String> = emptyList(),
)
