package com.valoser.futacha.hilt

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner
import dagger.hilt.android.testing.HiltTestApplication

/**
 * Runs the instrumented tests on HiltTestApplication (Phase 10, decision H-5). Used only
 * when the build is given -Pfutacha.hiltInstrumentation, which also limits the run to
 * @HiltAndroidTest classes; the other instrumented tests keep AndroidJUnitRunner and the
 * real FutachaApplication. (@CustomTestApplication cannot extend an @HiltAndroidApp class,
 * and the runner picks the Application before it sees any test, so one run cannot mix both.)
 */
class HiltTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader?, className: String?, context: Context?): Application =
        super.newApplication(cl, HiltTestApplication::class.java.name, context)
}
