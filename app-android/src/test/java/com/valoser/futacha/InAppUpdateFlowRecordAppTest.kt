package com.valoser.futacha

import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The in-app update record is one per process: a recreated Activity gets the same one, not a second over the file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class InAppUpdateFlowRecordAppTest {
    @Test fun everyActivityGetsTheProcesssOneRecord() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        assertSame(InAppUpdateFlowRecord.of(context), InAppUpdateFlowRecord.of(context))
    }
}
