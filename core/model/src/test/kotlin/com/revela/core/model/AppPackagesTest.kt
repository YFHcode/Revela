package com.revela.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class AppPackagesTest {

    @Test
    fun `fallback names are recognisable`() {
        assertEquals("Messenger", AppPackages.fallbackName("com.facebook.orca"))
        assertEquals("Instagram", AppPackages.fallbackName("com.instagram.android"))
        assertEquals("Chrome", AppPackages.fallbackName("com.android.chrome"))
        assertEquals("WhatsApp", AppPackages.fallbackName("com.whatsapp"))
        assertEquals("Glovo", AppPackages.fallbackName("com.glovo"))
    }
}
