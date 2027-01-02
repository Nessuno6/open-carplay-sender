package dev.carplaysender.app

import dev.carplaysender.shizuku.ICarDisplayService
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCallsCardTest {
    @Test
    fun saysWhatHappened() {
        assertTrue("Shizuku" in describeCallTest(null))
        assertTrue("no call" in describeCallTest(ICarDisplayService.CALL_TEST_NO_CALL))
        assertTrue("already" in describeCallTest(ICarDisplayService.CALL_TEST_BUSY))
        val nothing = describeCallTest(0)
        assertTrue("could not be heard" in nothing && "No beeps" in nothing)
        val some = describeCallTest(ICarDisplayService.CALL_TEST_HEARD or ICarDisplayService.CALL_TEST_ONE_BEEP or ICarDisplayService.CALL_TEST_THREE_BEEPS)
        assertTrue(some, "could be heard" in some && "groups of 1, 3." in some)
    }
}
