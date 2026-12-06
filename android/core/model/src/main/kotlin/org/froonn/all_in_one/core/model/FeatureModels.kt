package org.froonn.all_in_one.core.model

import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class FeatureId(val value: String)

enum class FeatureCategory {
    UTILITY,
    DESKTOP_BRIDGE,
    SYSTEM,
}

enum class HubCardSize {
    COMPACT,
    WIDE,
}

enum class StatusTone {
    NEUTRAL,
    ACTIVE,
    WARNING,
    ERROR,
    INFO,
}

enum class QuickActionKind {
    REFRESH,
    TOGGLE_ON,
    TOGGLE_OFF,
    SEND,
    OPEN,
}

data class QuickActionState(
    val kind: QuickActionKind,
    val contentDescription: String,
    val isBusy: Boolean = false,
)

data class FeatureMetadata(
    val id: FeatureId,
    val title: String,
    val category: FeatureCategory,
    val cardSize: HubCardSize = HubCardSize.COMPACT,
    val defaultOrder: Int = 100,
    val requiresBridge: Boolean = false,
)

data class HubCardSummary(
    val headline: String,
    val subtitle: String? = null,
    val status: StatusTone = StatusTone.NEUTRAL,
    val quickAction: QuickActionState? = null,
    val badgeCount: Int = 0,
)
