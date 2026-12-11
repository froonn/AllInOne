package org.froonn.all_in_one.core.model

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

enum class AppLanguage(val languageTag: String?) {
    SYSTEM(null),
    RUSSIAN("ru"),
    BELARUSIAN("be"),
    POLISH("pl"),
    ENGLISH("en");

    companion object {
        fun fromTag(tag: String?): AppLanguage = when {
            tag.isNullOrBlank() -> SYSTEM
            tag.startsWith("ru", ignoreCase = true) -> RUSSIAN
            tag.startsWith("be", ignoreCase = true) -> BELARUSIAN
            tag.startsWith("pl", ignoreCase = true) -> POLISH
            tag.startsWith("en", ignoreCase = true) -> ENGLISH
            else -> SYSTEM
        }
    }
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val amoledBlack: Boolean = false,
    val hiddenFeatureIds: Set<String> = emptySet(),
    val featureOrder: List<String> = emptyList(),
)
