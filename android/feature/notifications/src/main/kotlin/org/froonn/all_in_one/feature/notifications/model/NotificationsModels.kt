package org.froonn.all_in_one.feature.notifications.model

import kotlinx.serialization.Serializable

@Serializable
data class NotificationsSettings(
    val forwardCalls: Boolean = true,
    val autoPauseMediaOnCall: Boolean = true,
    val forwardOtpCodes: Boolean = true,
    val syncDnd: Boolean = true,
)

enum class CallEventState(val wireValue: String) {
    RINGING("ringing"),
    ANSWERED("answered"),
    ENDED("ended"),
}

data class ClassifiedCall(
    val key: String,
    val caller: String,
    val appName: String,
    val state: CallEventState,
)

data class OtpMatch(
    val code: String,
    val sender: String,
    val packageName: String,
    val snippet: String,
)

enum class NotificationEventKind {
    CALL,
    OTP,
    DND_OUTGOING,
    DND_INCOMING,
}

data class NotificationEventLogEntry(
    val id: String,
    val kind: NotificationEventKind,
    val title: String,
    val detail: String,
    val secretValue: String? = null,
    val timestampMillis: Long,
)
