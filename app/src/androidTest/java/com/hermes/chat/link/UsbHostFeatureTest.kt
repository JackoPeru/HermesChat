package com.hermes.chat.link

import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unico test instrumented: la piattaforma deve dichiarare la feature
 * android.hardware.usb.host (sul OnePlus 7 è presente). Tutto il resto del
 * trasporto USB richiede un secondo device collegato: sarebbe un falso positivo,
 * quindi NON è simulato e resta alla fase successiva.
 */
class UsbHostFeatureTest {

    @Test
    fun platformDeclaresUsbHostFeature() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(
            "il device deve esporre android.hardware.usb.host per il trasporto ADB host-side",
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST),
        )
    }
}
