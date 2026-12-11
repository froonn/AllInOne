package org.froonn.all_in_one.feature.notifications.domain

import org.froonn.all_in_one.feature.notifications.model.CallEventState
import org.froonn.all_in_one.feature.notifications.model.ClassifiedCall

/**
 * Classifies call notifications from native Samsung/Android dialers and VoIP messengers
 * (Telegram, WhatsApp, Viber, Signal) into [CallEventState.RINGING] or [CallEventState.ANSWERED].
 */
object CallNotificationClassifier {

    private val knownCallPackages = mapOf(
        "com.samsung.android.incallui" to "Phone",
        "com.android.incallui" to "Phone",
        "com.google.android.dialer" to "Phone",
        "com.android.server.telecom" to "Phone",
        "org.telegram.messenger" to "Telegram",
        "org.telegram.messenger.web" to "Telegram",
        "org.thunderdog.challegram" to "Telegram",
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp",
        "com.viber.voip" to "Viber",
        "org.thoughtcrime.securesms" to "Signal",
    )

    private val incomingHints = Regex(
        """(?iu)(incoming|входящ\w*|уваходн\w*|ringing|звонит|тэлефануе|вызов)""",
    )

    private val ongoingHints = Regex(
        """(?iu)(ongoing|active call|разговор|вызов идет|вызов идёт|идет вызов|ідзе выклік|tap to return|нажмите, чтобы вернуться|0\d:\d{2})""",
    )

    private val callHints = Regex(
        """(?iu)(incoming|входящ\w*|уваходн\w*|ongoing|звонок|вызов|выклік|voice call|video call|audio call)""",
    )

    fun classifyPosted(
        key: String,
        packageName: String,
        category: String?,
        title: String?,
        text: String?,
        isOngoing: Boolean,
    ): ClassifiedCall? {
        val knownApp = knownCallPackages[packageName]
        val isCallCategory = category.equals("call", ignoreCase = true)
        val combined = listOfNotNull(title, text).joinToString(" ").trim()

        if (!isCallCategory && knownApp == null) return null
        if (!isCallCategory && !callHints.containsMatchIn(combined)) return null

        val state = when {
            incomingHints.containsMatchIn(combined) -> CallEventState.RINGING
            ongoingHints.containsMatchIn(combined) -> CallEventState.ANSWERED
            isCallCategory && isOngoing -> CallEventState.RINGING
            else -> return null
        }

        val appName = knownApp ?: packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        val caller = title?.trim()?.takeIf { it.isNotEmpty() } ?: appName

        return ClassifiedCall(
            key = key,
            caller = caller,
            appName = appName,
            state = state,
        )
    }
}
