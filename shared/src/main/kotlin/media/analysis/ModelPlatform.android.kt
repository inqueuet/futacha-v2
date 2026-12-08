package com.valoser.futacha.shared.media.analysis

import android.content.Context
import okio.Path
import okio.Path.Companion.toPath

internal fun modelStoreDirectory(platformContext: Context?): Path =
    requireNotNull(platformContext).applicationContext.noBackupFilesDir.absolutePath.toPath().resolve("analysis_models")

/** 11-8: whether any model file is on disk, unverified (the hint for fetching the runtime early). Blocking. */
fun hasAnalysisModelFiles(context: Context): Boolean =
    java.io.File(modelStoreDirectory(context).toString()).listFiles()?.any { it.isFile && it.name.endsWith(".onnx") } == true
