package dev.carplaysender.launcher

import dev.carplaysender.dashboard.R
import dev.carplaysender.dashboard.style.AppIcon
import dev.carplaysender.dashboard.style.AppStyle
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIconTest {
    @Test
    fun `no style shows an icon of the other`() {
        val names = R.drawable::class.java.fields.associate { it.getInt(null) to it.name }
        for (icon in AppIcon.entries) for (on in listOf(false, true)) {
            assertTrue("$icon", names.getValue(icon.id(AppStyle.ONE_UI, on)).startsWith("oui_"))
            assertTrue("$icon", names.getValue(icon.id(AppStyle.EXPRESSIVE, on)).startsWith("sym_"))
        }
    }
}
