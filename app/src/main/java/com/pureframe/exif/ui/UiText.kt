package com.pureframe.exif.ui

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalResources

/**
 * A message built in a ViewModel and turned into text only when it is shown, so
 * it follows the current language even if the language changes while the
 * ViewModel lives on. Arguments that are themselves [UiText] are resolved too.
 */
sealed interface UiText {
    data class Res(@param:StringRes val id: Int, val args: List<Any> = emptyList()) : UiText
    data class Plural(@param:PluralsRes val id: Int, val count: Int, val args: List<Any> = listOf(count)) : UiText

    fun asString(resources: Resources): String {
        val resolved = when (this) {
            is Res -> args
            is Plural -> args
        }.map { if (it is UiText) it.asString(resources) else it }.toTypedArray()
        return when (this) {
            // Without arguments, skip formatting so a literal % in the text is left alone.
            is Res -> if (resolved.isEmpty()) resources.getString(id) else resources.getString(id, *resolved)
            is Plural -> resources.getQuantityString(id, count, *resolved)
        }
    }
}

@Composable
@ReadOnlyComposable
fun UiText.asString(): String = asString(LocalResources.current)
