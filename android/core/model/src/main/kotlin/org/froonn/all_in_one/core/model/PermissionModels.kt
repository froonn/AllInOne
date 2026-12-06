package org.froonn.all_in_one.core.model

enum class SystemPermissionId {
    POST_NOTIFICATIONS,
    MANAGE_EXTERNAL_STORAGE,
    IGNORE_BATTERY_OPTIMIZATIONS,
    ACCESS_NOTIFICATION_POLICY,
    NOTIFICATION_LISTENER,
}

data class PermissionRequirement(
    val id: SystemPermissionId,
    val title: String,
    val rationale: String,
    val requiredBy: Set<FeatureId> = emptySet(),
    val isOptional: Boolean = false,
)

data class PermissionStatus(
    val requirement: PermissionRequirement,
    val isGranted: Boolean,
)
