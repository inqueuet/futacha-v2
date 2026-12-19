package com.valoser.futacha.shared.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract

/**
 * Starts another app's screen and hands on its answer only when it said RESULT_OK: a cancel, or any other code, is no
 * answer even when it carries data (a file manager that put a readable URI on a cancel had its folder taken and written).
 * The plain StartActivityForResult is not used anywhere else (ActivityResultOkArchitectureTest).
 */
class StartForOkResult : ActivityResultContract<Intent, Intent?>() {
    override fun createIntent(context: Context, input: Intent): Intent = input

    override fun parseResult(resultCode: Int, intent: Intent?): Intent? = okResultData(resultCode, intent)
}

/** The data of an answer that said RESULT_OK; null for every other code. */
internal fun okResultData(resultCode: Int, intent: Intent?): Intent? = intent.takeIf { resultCode == Activity.RESULT_OK }
