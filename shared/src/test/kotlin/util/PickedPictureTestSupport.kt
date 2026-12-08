package com.valoser.futacha.shared.util

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files

/** Where the tests' picked pictures wait (owner 2026-12-07: a multiple pick holds its pictures in temp files). */
internal val testPickedPictureDirectory: File by lazy { Files.createTempDirectory("picked-pictures-test").toFile().apply { deleteOnExit() } }

/** These pictures as the multiple picker hands them over: each in its own temp file. */
internal fun List<ImageData>.staged(directory: File = testPickedPictureDirectory): List<PickedPicture> =
    runBlocking { map { PickedPicture.stage(directory, it) } }

/** These attachments as としあき(仮)'s pick hands them on: each in its own temp file. */
internal fun List<SanitizedAttachment>.stashed(directory: File = testPickedPictureDirectory): List<SanitizedAttachment.Stashed> =
    runBlocking { map { SanitizedAttachment.Stashed.of(it, directory) } }
