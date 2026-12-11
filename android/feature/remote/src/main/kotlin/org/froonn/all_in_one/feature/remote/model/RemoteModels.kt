package org.froonn.all_in_one.feature.remote.model

enum class RemoteAction(val wireValue: String) {
    SLIDE_NEXT("slide_next"),
    SLIDE_PREV("slide_prev"),
    SLIDE_START("slide_start"),
    SLIDE_START_CTRL_F5("slide_start_ctrl_f5"),
    SLIDE_ESCAPE("slide_escape"),
    MEDIA_PLAY_PAUSE("media_play_pause"),
    MEDIA_NEXT("media_next"),
    MEDIA_PREV("media_prev"),
    VOLUME_UP("volume_up"),
    VOLUME_DOWN("volume_down"),
    VOLUME_MUTE("volume_mute"),
    LOCK_SCREEN("lock_screen"),
}

sealed interface RemoteCommandOutcome {
    data class Sent(val action: RemoteAction, val peerCount: Int) : RemoteCommandOutcome
    data object BridgeOffline : RemoteCommandOutcome
    data object NoPeersConnected : RemoteCommandOutcome
}
