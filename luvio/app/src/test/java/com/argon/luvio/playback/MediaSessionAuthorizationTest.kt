package com.argon.luvio.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSessionAuthorizationTest {

    @Test
    fun `own app and system media controllers are allowed`() {
        assertTrue(isControllerAllowed("com.argon.luvio", "com.argon.luvio", false, false, false))
        assertTrue(isControllerAllowed("com.android.systemui", "com.argon.luvio", false, false, false))
        assertTrue(isControllerAllowed("com.google.android.projection.gearhead", "com.argon.luvio", false, false, false))
    }

    @Test
    fun `automotive and trusted controllers keep working`() {
        assertTrue(isControllerAllowed("vendor.car", "com.argon.luvio", false, true, false))
        assertTrue(isControllerAllowed("vendor.companion", "com.argon.luvio", false, false, true))
        assertTrue(isControllerAllowed("vendor.trusted", "com.argon.luvio", true, false, false))
    }

    @Test
    fun `an unknown third-party app is rejected`() {
        assertFalse(isControllerAllowed("com.example.malware", "com.argon.luvio", false, false, false))
    }
}
