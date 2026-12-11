package org.froonn.all_in_one.core.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Wraps [SnackbarHostState] so rapid consecutive actions immediately dismiss the previous snackbar
 * and show only the newest message instead of queuing old snackbars for seconds.
 */
class ReplacingSnackbarController(
    val hostState: SnackbarHostState,
    private val scope: CoroutineScope,
) {
    private var activeJob: Job? = null

    fun show(
        message: String,
        actionLabel: String? = null,
        withDismissAction: Boolean = false,
        duration: SnackbarDuration = SnackbarDuration.Short,
    ) {
        activeJob?.cancel()
        hostState.currentSnackbarData?.dismiss()
        activeJob = scope.launch {
            hostState.showSnackbar(
                message = message,
                actionLabel = actionLabel,
                withDismissAction = withDismissAction,
                duration = duration,
            )
        }
    }
}

@Composable
fun rememberReplacingSnackbar(
    hostState: SnackbarHostState = remember { SnackbarHostState() },
): ReplacingSnackbarController {
    val scope = rememberCoroutineScope()
    return remember(hostState, scope) {
        ReplacingSnackbarController(hostState = hostState, scope = scope)
    }
}
