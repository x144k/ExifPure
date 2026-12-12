package com.pureframe.exif.ui

import android.content.res.Resources
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class UiTextTest {

    private val resources = mock(Resources::class.java)

    @Test
    fun res_passesArgs() {
        `when`(resources.getString(1, 3, 5)).thenReturn("3 of 5")
        assertEquals("3 of 5", UiText.Res(1, listOf(3, 5)).asString(resources))
    }

    @Test
    fun plural_usesCountAsDefaultArg() {
        `when`(resources.getQuantityString(2, 4, 4)).thenReturn("4 photos")
        assertEquals("4 photos", UiText.Plural(2, 4).asString(resources))
    }

    @Test
    fun plural_withNestedText() {
        `when`(resources.getString(3)).thenReturn("Export failed")
        `when`(resources.getQuantityString(5, 2, 1, 2, "Export failed")).thenReturn("Exported 1, 2 failed: Export failed")
        val text = UiText.Plural(5, 2, listOf(1, 2, UiText.Res(3)))
        assertEquals("Exported 1, 2 failed: Export failed", text.asString(resources))
    }

    @Test
    fun nestedText_resolvedFirst() {
        `when`(resources.getString(3)).thenReturn("Unable to read this image")
        `when`(resources.getString(4, "Unable to read this image")).thenReturn("Export failed: Unable to read this image")
        val text = UiText.Res(4, listOf(UiText.Res(3)))
        assertEquals("Export failed: Unable to read this image", text.asString(resources))
    }
}
