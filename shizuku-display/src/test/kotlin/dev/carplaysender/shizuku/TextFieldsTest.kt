package dev.carplaysender.shizuku

import org.junit.Assert.assertEquals
import org.junit.Test

class TextFieldsTest {
    private fun find(display: Int, type: String, keyboard: String = "") = TextFields.find(
        """
        ClientState{a16fe2a mUid=10198 mPid=1116 mSelfReportedDisplayId=2}:
          selfReportedDisplayId=2
        mUserDataRepository=
          curClient=ClientState{16a4f16 mUid=10164 mPid=1769 mSelfReportedDisplayId=$display}
          mCurEditorInfo:
            inputType=$type imeOptions=0x10000003 privateImeOptions=null
          $keyboard
          mStartInputHistory:
            inputType=0x0 imeOptions=0x0
        """.trimIndent().reader().buffered(), displayId = 2
    )

    @Test
    fun `only a text field on this display counts`() {
        assertEquals(ICarDisplayService.FIELD_ACTIVE, find(2, "0x300001"))
        assertEquals("on the phone", ICarDisplayService.FIELD_NONE, find(0, "0x300001", "mImeWindowVis=3"))
        assertEquals("no field", ICarDisplayService.FIELD_NONE, find(2, "0x0"))
        assertEquals(ICarDisplayService.FIELD_NONE, TextFields.find("nothing of use".reader().buffered(), 2))
    }

    @Test
    fun `it knows whether the keyboard is in the way`() {
        assertEquals(ICarDisplayService.FIELD_WITH_KEYBOARD, find(2, "0x300001", "mImeWindowVis=3"))
        assertEquals("loaded but not visible", ICarDisplayService.FIELD_ACTIVE, find(2, "0x300001", "mImeWindowVis=1"))
        assertEquals(ICarDisplayService.FIELD_ACTIVE, find(2, "0x300001", "mImeWindowVis=0"))
    }
}
