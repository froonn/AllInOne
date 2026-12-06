package org.froonn.all_in_one.core.ui.text

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import org.froonn.all_in_one.core.model.UiText

@Composable
fun UiText.asString(): String = when (this) {
    is UiText.Plain -> value
    is UiText.Res -> if (args.isEmpty()) {
        stringResource(resId)
    } else {
        stringResource(resId, *args.toTypedArray())
    }
    is UiText.Plural -> if (args.isEmpty()) {
        pluralStringResource(resId, quantity, quantity)
    } else {
        pluralStringResource(resId, quantity, *args.toTypedArray())
    }
    is UiText.Composite -> parts.map { it.asString() }.filter { it.isNotEmpty() }.joinToString(separator)
}

fun UiText.resolve(context: Context): String = when (this) {
    is UiText.Plain -> value
    is UiText.Res -> if (args.isEmpty()) {
        context.getString(resId)
    } else {
        context.getString(resId, *args.toTypedArray())
    }
    is UiText.Plural -> if (args.isEmpty()) {
        context.resources.getQuantityString(resId, quantity, quantity)
    } else {
        context.resources.getQuantityString(resId, quantity, *args.toTypedArray())
    }
    is UiText.Composite -> parts.map { it.resolve(context) }.filter { it.isNotEmpty() }.joinToString(separator)
}
