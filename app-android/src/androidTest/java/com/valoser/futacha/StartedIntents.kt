package com.valoser.futacha

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Every activity the app starts, by the intent itself; none of those [answers] takes really opens.
 *
 * A monitor made from an `IntentFilter` counts only what the filter matches, and Android never matches an intent with an
 * address to a filter that names no scheme: a check that "nothing was opened" by such a count held whatever was opened.
 * A structural test (DeviceTestHelpersArchitectureTest) keeps the device tests on this one.
 */
internal class StartedIntents(private val answers: (Intent) -> Boolean) : Instrumentation.ActivityMonitor() {
    val seen = CopyOnWriteArrayList<Intent>()

    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
        if (!answers(intent)) return null
        seen += intent
        return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
    }
}

/** Runs [block] with the started activities recorded; [answers] says which ones are kept from opening (all of them). */
internal inline fun <T> recordingStartedIntents(noinline answers: (Intent) -> Boolean = { true }, block: (StartedIntents) -> T): T {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val started = StartedIntents(answers)
    instrumentation.addMonitor(started)
    return try { block(started) } finally { instrumentation.removeMonitor(started) }
}
