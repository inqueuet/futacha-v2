package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.rememberNewestCall
import androidx.core.content.edit
import androidx.activity.result.PickVisualMediaRequest
import com.valoser.futacha.shared.util.MAX_PICKED_IMAGE_BYTES
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import android.content.Intent
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.app.Activity
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.mode.ExperienceProfileSessionToken
import com.valoser.futacha.shared.mode.ExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.mode.LocalExperienceProfileUiController
import com.valoser.futacha.shared.mode.isExperienceProfileSessionCurrent
import com.valoser.futacha.shared.mode.rememberExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.ui.picker.readImageDataFromUri
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.compressCompatPostImage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.util.AndroidGrantSystem
import com.valoser.futacha.shared.util.StartForOkResult
import com.valoser.futacha.shared.util.appGrants

private const val COMPAT_PICKER_PREFERENCES = "compat_reference_file_picker"

private const val COMPAT_PICKER_COMPONENT_KEY = "component"

private fun rememberedCompatPickerComponent(context: Context): ComponentName? {
    val flattened = context.getSharedPreferences(COMPAT_PICKER_PREFERENCES, Context.MODE_PRIVATE)
        .getString(COMPAT_PICKER_COMPONENT_KEY, null)
        ?: return null
    val component = ComponentName.unflattenFromString(flattened) ?: return null
    return runCatching {
        context.packageManager.getActivityInfo(component, 0)
        component
    }.getOrElse {
        context.getSharedPreferences(COMPAT_PICKER_PREFERENCES, Context.MODE_PRIVATE)
            .edit { remove(COMPAT_PICKER_COMPONENT_KEY) }
        null
    }
}

private fun rememberCompatPickerComponent(context: Context, component: ComponentName) {
    context.getSharedPreferences(COMPAT_PICKER_PREFERENCES, Context.MODE_PRIVATE)
        .edit { putString(COMPAT_PICKER_COMPONENT_KEY, component.flattenToString()) }
}

// "image/jpeg,image/png" picks only those types: the intent type is the shared top-level type and the list goes in EXTRA_MIME_TYPES.
internal fun pickerMimeTypes(mimeType: String): Pair<String, Array<String>?> {
    val list = mimeType.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (list.size < 2) return mimeType to null
    val top = list.map { it.substringBefore('/') }.distinct().singleOrNull()
    return (if (top != null) "$top/*" else "*/*") to list.toTypedArray()
}

// Every intent path takes the same list form, so a caller passing "image/jpeg,image/png" never sends it as one type.
private fun Intent.setPickerMimeTypes(mimeType: String) {
    val (type, extra) = pickerMimeTypes(mimeType)
    this.type = type
    if (extra != null) putExtra(Intent.EXTRA_MIME_TYPES, extra)
}

private class GetContentWithMimeList : ActivityResultContracts.GetContent() {
    override fun createIntent(context: Context, input: String): Intent {
        val (type, extra) = pickerMimeTypes(input)
        return super.createIntent(context, type).apply { if (extra != null) putExtra(Intent.EXTRA_MIME_TYPES, extra) }
    }
}

private fun <I> launchPickerOrNotify(
    context: Context,
    launcher: ExperienceProfileActivityResultLauncher<I>,
    input: I,
    logLabel: String,
    userMessage: String,
    purpose: String? = null,
): Boolean = when (openPickerOrNotify(context, launcher, input, logLabel, userMessage, purpose)) {
    // Either way a picker of this launcher shows.
    com.valoser.futacha.shared.mode.ResultLaunch.STARTED, com.valoser.futacha.shared.mode.ResultLaunch.ALREADY_WAITING -> true
    null -> false
}

/** What the launch did; null when it failed, which is told here. */
private fun <I> openPickerOrNotify(
    context: Context,
    launcher: ExperienceProfileActivityResultLauncher<I>,
    input: I,
    logLabel: String,
    userMessage: String,
    purpose: String?,
): com.valoser.futacha.shared.mode.ResultLaunch? = try {
    launcher.launch(input, purpose)
} catch (error: Exception) {
    Logger.e("ImagePicker", "Failed to launch $logLabel", error)
    android.widget.Toast.makeText(context, userMessage, android.widget.Toast.LENGTH_LONG).show()
    null
}

/** What asking for the folder picker did. What waits for its folder may be kept only once it [STARTED] for that. */
enum class FolderPickerOpening {
    STARTED,

    /** The picker opened before still waits, and keeps the purpose it was opened with; this one is not taken. */
    ALREADY_WAITING,

    /** No picker could be shown; the person has been told. */
    NOT_SHOWN,
}

private fun folderPickerOpening(launch: com.valoser.futacha.shared.mode.ResultLaunch?): FolderPickerOpening = when (launch) {
    com.valoser.futacha.shared.mode.ResultLaunch.STARTED -> FolderPickerOpening.STARTED
    com.valoser.futacha.shared.mode.ResultLaunch.ALREADY_WAITING -> FolderPickerOpening.ALREADY_WAITING
    null -> FolderPickerOpening.NOT_SHOWN
}

// The photo picker needs at least 2 and at most the system limit; the
// callback still trims to maxCount in case a fallback picker ignores it.
internal fun multiplePickerMaxItems(maxCount: Int, systemLimit: Int = photoPickerSystemLimit()): Int =
    maxCount.coerceAtMost(systemLimit).coerceAtLeast(2)

private fun photoPickerSystemLimit(): Int =
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        runCatching { android.provider.MediaStore.getPickImagesMaxLimit() }.getOrDefault(Int.MAX_VALUE)
    } else Int.MAX_VALUE

/**
 * Picks several pictures at once (Android: the system's multiple GET_CONTENT; iOS: PHPicker with a limit of
 * [maxCount]). Null where the platform has no such picker, so the entry is not shown. Each picture is read with the
 * single picker's limits; the ones that cannot be read are dropped. What there is to tell about the pick (pictures that
 * could not be read, more than [maxCount] chosen) goes to [onImagesSelected] with the pictures, for the receiver to put
 * before its own message (external review 2026-12-08: told through [onSelectionError] first, it was replaced at once by
 * the receiver's 「1枚目を添付しました」, or cleared); [onSelectionError] tells it only when no picture was read.
 *
 * Owner 2026-12-07 (external review 12-07): each picture is written to a temp file in the app cache as soon as it is
 * read, so the pick holds one picture in memory at a time (it held up to 10 × 32 MB). The receiver reads them back one
 * by one and discards them ([com.valoser.futacha.shared.ui.toshiaki.applyCompatPickedPictures] does both).
 */
@Composable
fun rememberMultipleImagePickerLauncher(
    maxCount: Int,
    maxBytes: Long = MAX_PICKED_IMAGE_BYTES,
    /**
     * The post form picking: its change is asked for as the picker opens, the read and [onImagesSelected] run as that
     * change (counted in [com.valoser.futacha.shared.ui.picker.PostFormWork.isWorking]), and a change asked for since
     * (another pick, a shared picture, a removal) drops this one before it hands anything on.
     */
    work: com.valoser.futacha.shared.ui.picker.PostFormWork,
    /**
     * Whether the first picture chosen becomes the attachment: the form has none as the picker opens, and the board takes
     * one. Otherwise every picture goes along with it (あぷ小, the あいもげ 2nd and 3rd): after the app ended behind the
     * picker they are not taken, and the person is told.
     */
    firstIsTheAttachment: () -> Boolean,
    /**
     * Whether the pictures after the first only wait beside it and go with the post (あいもげ): they are taken like the first
     * one after the app ended behind the picker. False where they would go outside on their own at once (あぷ小).
     */
    restGoWithTheFirst: Boolean,
    /**
     * Runs inside the pick's change, with its request: whatever it changes in the form goes through
     * [com.valoser.futacha.shared.ui.picker.PostFormWork.commitNow] with it, and an outside send (あぷ小) checks it first.
     * The pictures are its own (it discards them).
     */
    onImagesSelected: suspend (
        pictures: List<com.valoser.futacha.shared.util.PickedPicture>,
        notice: String?,
        request: com.valoser.futacha.shared.util.ChangeRequest<com.valoser.futacha.shared.ui.picker.PostFormSlot>,
    ) -> Unit,
    onSelectionError: (String) -> Unit = {}
): (() -> Unit)? {
    val context = pickerHostContext(LocalContext.current)
    val coroutineScope = rememberCoroutineScope()
    val profileController by rememberUpdatedState(LocalExperienceProfileUiController.current)
    val selected by rememberUpdatedState(onImagesSelected)
    val failed by rememberUpdatedState(onSelectionError)
    val firstAttached by rememberUpdatedState(firstIsTheAttachment)
    if (context !is Activity) return null
    val launcher = com.valoser.futacha.shared.mode.rememberPurposeResultLauncher(
        contract = ActivityResultContracts.PickMultipleVisualMedia(multiplePickerMaxItems(maxCount))
    ) { uris, session, purpose ->
        if (uris.isEmpty() || isActivityUnavailable(context)) return@rememberPurposeResultLauncher
        // A request of another draft, or one a newer change replaced, hands nothing on.
        val request = work.request(purpose) { failed(com.valoser.futacha.shared.ui.picker.POST_FORM_PICK_LOST) } ?: return@rememberPurposeResultLauncher
        val isLatest = { work.isLatest(request) }
        // Chosen before the app ended: nothing goes outside (あぷ小) on its own, so only the first one is taken there.
        val onlyTheFirst = request.fromEndedProcess && !restGoWithTheFirst
        val taken = if (onlyTheFirst) 1 else maxCount
        val _ = work.start(coroutineScope, request) {
            val directory = java.io.File(context.cacheDir, com.valoser.futacha.shared.util.PICKED_PICTURES_DIRECTORY)
            withContext(Dispatchers.IO) { com.valoser.futacha.shared.util.PickedPicture.sweep(directory) }
            val picked = mutableListOf<com.valoser.futacha.shared.util.PickedPicture>()
            // Whether each chosen picture could be read, in the order chosen (G12: which one became the first).
            val readInOrder = mutableListOf<Boolean>()
            var read = false
            try {
                for (uri in uris.take(taken)) {
                    val before = picked.size
                    stageMultiplePick(context, uri, maxBytes, directory, picked)
                    readInOrder += picked.size > before
                }
                read = true
            } finally {
                if (!read) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    picked.forEach(com.valoser.futacha.shared.util.PickedPicture::discard)
                }
            }
            if (!isLatest() || !isExperienceProfileSessionCurrent(session, profileController)) {
                withContext(Dispatchers.IO) { picked.forEach(com.valoser.futacha.shared.util.PickedPicture::discard) }
                return@start
            }
            val notice = if (onlyTheFirst) multiplePickAfterTheEndNotice(firstRead = picked.isNotEmpty(), chosen = uris.size)
            else multiplePickNotice(readInOrder, chosen = uris.size, maxCount = maxCount)
            if (picked.isNotEmpty()) selected(picked, notice, request) else notice?.let(failed)
        }
    }
    return rememberNewestCall { ->
        launchPickerOrNotify(
            context,
            launcher,
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
            "multiple photo picker",
            "画像・動画の選択に対応したアプリがありません",
            // Asked for as the picker opens: what the form had then decides where the pictures go. A picker already
            // waited for keeps its own request (a new one would make the coming result stale).
            purpose = if (launcher.waiting) null else work.purpose(
                work.ask(),
                if (firstAttached()) com.valoser.futacha.shared.ui.picker.PickAfterTheAppEnded.TAKE
                else com.valoser.futacha.shared.ui.picker.PickAfterTheAppEnded.TELL
            )
        )
    }
}

/**
 * What a form's single pick does when the app ended behind the picker: an attachment is taken; a file for あぷ小 is told
 * instead, as ふたったー風 sends it as soon as it is read.
 */
internal fun pickAfterTheAppEnded(piece: com.valoser.futacha.shared.ui.picker.PostFormPiece): com.valoser.futacha.shared.ui.picker.PickAfterTheAppEnded =
    when (piece) {
        com.valoser.futacha.shared.ui.picker.PostFormPiece.ATTACHMENT -> com.valoser.futacha.shared.ui.picker.PickAfterTheAppEnded.TAKE
        com.valoser.futacha.shared.ui.picker.PostFormPiece.UPLOAD -> com.valoser.futacha.shared.ui.picker.PickAfterTheAppEnded.TELL
    }

/** What a several-picture pick that came back after the app ended says: only its first picture is taken. */
internal fun multiplePickAfterTheEndNotice(firstRead: Boolean, chosen: Int): String? = when {
    !firstRead && chosen > 1 -> "選んでいる間にアプリが終了し、1枚目を読み込めませんでした。もう一度選んでください"
    !firstRead -> ATTACHMENT_LOAD_FAILURE_MESSAGE
    chosen > 1 -> "選んでいる間にアプリが終了したため、2枚目からは使いません。必要ならもう一度選んでください"
    else -> null
}

/** Reads one chosen picture and stages it into [picked]; one that cannot be read or written is left out. */
private suspend fun stageMultiplePick(
    context: android.content.Context,
    uri: android.net.Uri,
    maxBytes: Long,
    directory: java.io.File,
    picked: MutableList<com.valoser.futacha.shared.util.PickedPicture>,
) {
    val data = withContext(Dispatchers.IO) { readImageDataFromUri(context, uri, maxBytes) } ?: return
    val normalized = if (data.fileName.substringAfterLast('.', "").lowercase() in setOf("heic", "heif")) {
        compressCompatPostImage(data, maxBytes.toInt()).getOrNull()
    } else data
    if (normalized != null) {
        // A picture that cannot be written counts as one that could not be read.
        com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { com.valoser.futacha.shared.util.PickedPicture.stage(directory, normalized) }
            .getOrNull()?.let(picked::add)
    }
}

/**
 * What a several-picture pick tells before the receiver's own message: [multiplePickReadMessage], and that only the first
 * [maxCount] of [chosen] pictures are used. Null when there is nothing to tell.
 */
internal fun multiplePickNotice(readInOrder: List<Boolean>, chosen: Int, maxCount: Int): String? =
    listOfNotNull(
        multiplePickReadMessage(readInOrder),
        if (chosen > maxCount) "選べるのは${maxCount}枚までです。先の${maxCount}枚を使います" else null,
    ).joinToString("。").ifEmpty { null }

/**
 * The message of a several-picture pick some of whose pictures could not be read ([readInOrder]: one flag per chosen
 * picture, in order), null when all were read. When the first could not be read, the one used first instead is named
 * (audit 2026-12-08 G12: the rest moved up silently, so another picture became the first).
 */
internal fun multiplePickReadMessage(readInOrder: List<Boolean>): String? {
    if (readInOrder.all { it }) return null
    val firstRead = readInOrder.indexOfFirst { it }
    return if (readInOrder.firstOrNull() == false && firstRead > 0) {
        "$ATTACHMENT_LOAD_FAILURE_MESSAGE。1枚目を読めなかったので、${firstRead + 1}枚目を1枚目として使います"
    } else ATTACHMENT_LOAD_FAILURE_MESSAGE
}

/**
 * Platform-specific attachment picker launcher
 */
@Composable
fun rememberAttachmentPickerLauncher(
    preference: AttachmentPickerPreference = AttachmentPickerPreference.MEDIA,
    mimeType: String = "image/*",
    maxBytes: Long = MAX_PICKED_IMAGE_BYTES,
    /**
     * Run inside the pick's own read: a follow-up it awaits (a strip, a shrink) is cancelled with it when the picker
     * opens again, so an older pick never lands after a newer one (PickerReadArchitectureTest).
     */
    onImageSelected: suspend (com.valoser.futacha.shared.util.ImageData) -> Unit,
    preferredFileManagerPackage: String? = null,
    onSelectionError: (String) -> Unit = {},
    onPasteImage: (() -> Unit)? = null
): () -> Unit {
    val launch = rememberPurposeAttachmentPickerLauncher(
        preference = preference,
        mimeType = mimeType,
        maxBytes = maxBytes,
        onImageSelected = { image, _ -> onImageSelected(image) },
        preferredFileManagerPackage = preferredFileManagerPackage,
        onSelectionError = onSelectionError,
        onPasteImage = onPasteImage,
    )
    return remember(launch) { { launch(null) } }
}

/**
 * A post form's attachment (or あぷ小) picker: the change is asked for as the picker opens, the file is read as that
 * change, and [onImageSelected] runs inside it with its request, for the form to commit through
 * [com.valoser.futacha.shared.ui.picker.PostFormWork.commitNow]. A change asked for since the picker opened (another
 * pick, a shared or pasted picture, a removal, a reset) drops this one.
 */
@Composable
fun rememberPostAttachmentPickerLauncher(
    work: com.valoser.futacha.shared.ui.picker.PostFormWork,
    piece: com.valoser.futacha.shared.ui.picker.PostFormPiece = com.valoser.futacha.shared.ui.picker.PostFormPiece.ATTACHMENT,
    preference: AttachmentPickerPreference = AttachmentPickerPreference.MEDIA,
    mimeType: String = "image/*",
    maxBytes: Long = MAX_PICKED_IMAGE_BYTES,
    onImageSelected: suspend (
        com.valoser.futacha.shared.util.ImageData,
        com.valoser.futacha.shared.util.ChangeRequest<com.valoser.futacha.shared.ui.picker.PostFormSlot>,
    ) -> Unit,
    preferredFileManagerPackage: String? = null,
    onSelectionError: (String) -> Unit = {},
    onPasteImage: (() -> Unit)? = null
): () -> Unit {
    val launch = rememberPurposeAttachmentPickerLauncher(
        preference = preference,
        mimeType = mimeType,
        maxBytes = maxBytes,
        onImageSelected = { image, purpose -> work.request(purpose, piece, lost = {})?.let { request -> onImageSelected(image, request) } },
        preferredFileManagerPackage = preferredFileManagerPackage,
        onSelectionError = onSelectionError,
        onPasteImage = onPasteImage,
        work = work,
        piece = piece,
    )
    return remember(launch) { { launch(null) } }
}

/**
 * As [rememberAttachmentPickerLauncher], opened with what it is for: the purpose is saved with the wait for the other
 * app (it outlives the screen being made again and the process ending) and comes back with the file. A second opening
 * while one is waited for keeps the first one's purpose. What a pick is for is never kept in screen state.
 */
@Composable
fun rememberPurposeAttachmentPickerLauncher(
    preference: AttachmentPickerPreference = AttachmentPickerPreference.MEDIA,
    mimeType: String = "image/*",
    maxBytes: Long = MAX_PICKED_IMAGE_BYTES,
    /**
     * Run inside the pick's own read: a follow-up it awaits (a strip, a shrink) is cancelled with it when the picker
     * opens again, so an older pick never lands after a newer one (PickerReadArchitectureTest).
     */
    onImageSelected: suspend (com.valoser.futacha.shared.util.ImageData, purpose: String?) -> Unit,
    preferredFileManagerPackage: String? = null,
    onSelectionError: (String) -> Unit = {},
    /**
     * Offered as a third choice where the platform asks where to pick from (iOS 「添付ファイルを選択」, may 1447450917:
     * the paste was only under その他). Ignored where no such question is asked.
     */
    onPasteImage: (() -> Unit)? = null,
    /**
     * A post form's picker ([rememberPostAttachmentPickerLauncher]): the change of [piece] is asked for as the picker
     * opens (the purpose given is not used then), the file's read runs as that change and is counted in
     * [com.valoser.futacha.shared.ui.picker.PostFormWork.isWorking], and a change asked for since drops it.
     */
    work: com.valoser.futacha.shared.ui.picker.PostFormWork? = null,
    piece: com.valoser.futacha.shared.ui.picker.PostFormPiece = com.valoser.futacha.shared.ui.picker.PostFormPiece.ATTACHMENT,
): (purpose: String?) -> Unit {
    val context = pickerHostContext(LocalContext.current)
    val coroutineScope = rememberCoroutineScope()
    val profileController by rememberUpdatedState(LocalExperienceProfileUiController.current)
    val currentOnSelectionError by rememberUpdatedState(onSelectionError)
    val currentOnImageSelected by rememberUpdatedState(onImageSelected)
    val reads = remember(coroutineScope) { com.valoser.futacha.shared.util.LatestPickedRead(coroutineScope) }
    // The chooser of 「毎回選ぶ」: dismissed with this screen, and shown only on a live activity.
    val chooser = com.valoser.futacha.shared.ui.util.rememberPlatformDialog()
    if (context !is Activity) {
        return rememberNewestCall { _ ->
            Logger.w("ImagePicker", "ActivityResultRegistryOwner is unavailable; attachment picker is disabled")
            currentOnSelectionError(ATTACHMENT_LOAD_FAILURE_MESSAGE)
            android.widget.Toast.makeText(
                context,
                "この画面では添付ピッカーを起動できません",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }
    fun handleImageUri(uri: Uri, session: ExperienceProfileSessionToken, purpose: String?) {
        if (isActivityUnavailable(context)) {
            Logger.w("ImagePicker", "Ignoring picker result because Activity is unavailable")
            return
        }
        val read: suspend (isLatest: () -> Boolean) -> Unit = read@{ isLatest ->
            if (isActivityUnavailable(context)) {
                Logger.w("ImagePicker", "Skipping image read because Activity is unavailable")
                return@read
            }
            val imageData = withContext(Dispatchers.IO) {
                readImageDataFromUri(context, uri, maxBytes)
            }
            if (!isLatest()) return@read
            if (!isExperienceProfileSessionCurrent(session, profileController)) {
                Logger.w("ImagePicker", "Dropping decoded image because the experience profile session changed")
                return@read
            }
            if (imageData != null) {
                var refused = ATTACHMENT_LOAD_FAILURE_MESSAGE
                val normalized = if (imageData.fileName.substringAfterLast('.', "").lowercase() in setOf("heic", "heif")) {
                    compressCompatPostImage(imageData, maxBytes.toInt())
                        .onFailure { if (it is com.valoser.futacha.shared.util.NotEnoughMemoryException) refused = com.valoser.futacha.shared.util.NOT_ENOUGH_MEMORY_MESSAGE }
                        .getOrNull()
                } else imageData
                // Decoding may suspend while the user switches profiles.
                if (!isLatest() || !isExperienceProfileSessionCurrent(session, profileController)) return@read
                if (normalized != null) currentOnImageSelected(normalized, purpose)
                else currentOnSelectionError(refused)
            } else {
                currentOnSelectionError(ATTACHMENT_LOAD_FAILURE_MESSAGE)
            }
        }
        val form = work
        if (form == null) {
            val _ = reads.start(read)
        } else {
            // A request of another draft, or one a newer change replaced, reads nothing; one of a process that ended
            // behind the picker is the draft's still.
            val request = form.request(purpose, piece) { currentOnSelectionError(com.valoser.futacha.shared.ui.picker.POST_FORM_PICK_LOST) } ?: return
            val _ = form.start(coroutineScope, request) { read { form.isLatest(request) } }
        }
    }
    val getContentLauncher = com.valoser.futacha.shared.mode.rememberPurposeResultLauncher(
        contract = GetContentWithMimeList()
    ) { uri, session, purpose ->
        uri?.let {
            handleImageUri(it, session, purpose)
        }
    }
    val openDocumentLauncher = com.valoser.futacha.shared.mode.rememberPurposeResultLauncher(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri, session, purpose ->
        uri?.let {
            handleImageUri(it, session, purpose)
        }
    }
    val packageAwareLauncher = com.valoser.futacha.shared.mode.rememberPurposeResultLauncher(
        contract = StartForOkResult()
    ) { data, session, purpose ->
        val uri = data?.data ?: return@rememberPurposeResultLauncher
        handleImageUri(uri, session, purpose)
    }

    val waitedFor = { getContentLauncher.waiting || openDocumentLauncher.waiting || packageAwareLauncher.waiting }
    return rememberNewestCall { given ->
        reads.cancel()
        // A post form asks for its change as the picker opens; a picker already waited for keeps its own request.
        val purpose = work?.let { form -> if (waitedFor()) null else form.purpose(form.ask(piece), pickAfterTheAppEnded(piece)) } ?: given
        when (preference) {
            AttachmentPickerPreference.MEDIA -> {
                val preferredPackage = preferredFileManagerPackage
                if (preferredPackage != null) {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        setPickerMimeTypes(mimeType)
                        addCategory(Intent.CATEGORY_OPENABLE)
                        setPackage(preferredPackage)
                    }
                    try {
                        // ALREADY_WAITING: a picker of this launcher shows already; nothing of this screen was set.
                        val _ = packageAwareLauncher.launch(intent, purpose)
                    } catch (e: Exception) {
                        Logger.e("ImagePicker", "Failed to launch preferred file manager for GET_CONTENT", e)
                        launchPickerOrNotify(
                            context,
                            getContentLauncher,
                            mimeType,
                            "fallback GET_CONTENT picker",
                            "ファイル選択に対応したアプリがありません",
                            purpose = purpose
                        )
                    }
                } else {
                    launchPickerOrNotify(
                        context,
                        getContentLauncher,
                        mimeType,
                        "GET_CONTENT picker",
                        "ファイル選択に対応したアプリがありません",
                        purpose = purpose
                    )
                }
            }
            AttachmentPickerPreference.COMPAT_REFERENCE_GET_CONTENT -> {
                coroutineScope.launch {
                    // The remembered app is checked off the main thread: the package manager is a call to the system.
                    val rememberedComponent = withContext(com.valoser.futacha.shared.util.AppDispatchers.io) {
                        rememberedCompatPickerComponent(context)
                    }
                    if (rememberedComponent == null) {
                        launchPickerOrNotify(
                            context,
                            getContentLauncher,
                            mimeType,
                            "compatibility GET_CONTENT picker",
                            "ファイル選択に対応したアプリがありません",
                            purpose = purpose
                        )
                    } else {
                        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                            setPickerMimeTypes(mimeType)
                            addCategory(Intent.CATEGORY_OPENABLE)
                            component = rememberedComponent
                        }
                        try {
                            // ALREADY_WAITING: a picker of this launcher shows already; nothing of this screen was set.
                            val _ = packageAwareLauncher.launch(intent, purpose)
                        } catch (e: Exception) {
                            Logger.e("ImagePicker", "Failed to launch remembered compatibility picker", e)
                            launchPickerOrNotify(
                                context,
                                getContentLauncher,
                                mimeType,
                                "fallback compatibility GET_CONTENT picker",
                                "ファイル選択に対応したアプリがありません",
                                purpose = purpose
                            )
                        }
                    }
                }
            }
            AttachmentPickerPreference.DOCUMENT -> {
                val preferredPackage = preferredFileManagerPackage
                if (preferredPackage != null) {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        setPickerMimeTypes(mimeType)
                        setPackage(preferredPackage)
                    }
                    try {
                        // ALREADY_WAITING: a picker of this launcher shows already; nothing of this screen was set.
                        val _ = packageAwareLauncher.launch(intent, purpose)
                    } catch (e: Exception) {
                        Logger.e("ImagePicker", "Failed to launch preferred file manager for OPEN_DOCUMENT", e)
                        launchPickerOrNotify(
                            context,
                            openDocumentLauncher,
                            pickerMimeTypes(mimeType).let { (type, list) -> list ?: arrayOf(type) },
                            "fallback OPEN_DOCUMENT picker",
                            "ファイル選択に対応したアプリがありません",
                            purpose = purpose
                        )
                    }
                } else {
                    launchPickerOrNotify(
                        context,
                        openDocumentLauncher,
                        pickerMimeTypes(mimeType).let { (type, list) -> list ?: arrayOf(type) },
                        "OPEN_DOCUMENT picker",
                        "ファイル選択に対応したアプリがありません",
                        purpose = purpose
                    )
                }
            }
            AttachmentPickerPreference.ALWAYS_ASK -> {
                val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    setPickerMimeTypes(mimeType)
                    addCategory(Intent.CATEGORY_OPENABLE)
                }
                coroutineScope.launch {
                    // The package manager is asked off the main thread: each question crosses to the system.
                    val candidates = withContext(com.valoser.futacha.shared.util.AppDispatchers.io) {
                        @Suppress("DEPRECATION")
                        context.packageManager.queryIntentActivities(
                            getContentIntent,
                            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY or
                                android.content.pm.PackageManager.GET_RESOLVED_FILTER
                        ).filterNot { candidate ->
                            candidate.activityInfo.name.contains("Trampoline", ignoreCase = true)
                        }.distinctBy { candidate ->
                            candidate.activityInfo.packageName to candidate.activityInfo.name
                        }.map { candidate -> candidate to candidate.loadLabel(context.packageManager).toString() }
                    }
                    if (candidates.isEmpty()) {
                        chooser.show(context) { builder ->
                            builder
                                .setTitle("ファイル選択アプリを選択")
                                .setMessage("ファイル選択に対応したアプリがありません")
                                .setPositiveButton("閉じる", null)
                        }
                        return@launch
                    }
                    val labels = candidates.map { it.second }.toTypedArray()
                    chooser.show(context) { builder ->
                        builder
                            .setTitle("ファイル選択アプリを選択")
                            .setItems(labels) { _, selectedIndex ->
                                val selected = candidates[selectedIndex].first
                                val component = ComponentName(
                                    selected.activityInfo.packageName,
                                    selected.activityInfo.name
                                )
                                rememberCompatPickerComponent(context, component)
                                try {
                                    // ALREADY_WAITING: a picker of this launcher shows already; nothing of this screen was set.
                                    val _ = packageAwareLauncher.launch(
                                        Intent(getContentIntent).setComponent(component),
                                        purpose
                                    )
                                } catch (e: Exception) {
                                    Logger.e("ImagePicker", "Failed to launch selected GET_CONTENT picker", e)
                                    launchPickerOrNotify(
                                        context,
                                        getContentLauncher,
                                        mimeType,
                                        "fallback selected GET_CONTENT picker",
                                        "ファイル選択に対応したアプリがありません",
                                        purpose = purpose
                                    )
                                }
                            }
                    }
                }
            }
            AttachmentPickerPreference.LEGACY_GET_CONTENT -> {
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply { setPickerMimeTypes(mimeType) }
                try {
                    // ALREADY_WAITING: a picker of this launcher shows already; nothing of this screen was set.
                    val _ = packageAwareLauncher.launch(intent, purpose)
                } catch (e: Exception) {
                    Logger.e("ImagePicker", "Failed to launch legacy GET_CONTENT picker", e)
                    launchPickerOrNotify(
                        context,
                        getContentLauncher,
                        mimeType,
                        "fallback legacy GET_CONTENT picker",
                        "ファイル選択に対応したアプリがありません",
                        purpose = purpose
                    )
                }
            }
        }
    }
}

/**
 * Platform-specific image picker button
 */
@Composable
fun ImagePickerButton(
    onImageSelected: (ImageData) -> Unit,
    preference: AttachmentPickerPreference = AttachmentPickerPreference.MEDIA,
    preferredFileManagerPackage: String? = null
) {
    val launchPicker = rememberAttachmentPickerLauncher(
        preference = preference,
        onImageSelected = onImageSelected,
        preferredFileManagerPackage = preferredFileManagerPackage
    )

    Button(
        onClick = { launchPicker() }
    ) {
        Icon(
            imageVector = Icons.Outlined.Image,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text("画像を選択")
    }
}

/**
 * Platform-specific directory picker launcher
 */
@Composable
fun rememberDirectoryPickerLauncher(
    /**
     * Run inside the pick's own read: what it awaits (recording the folder as a setting) is cancelled with it when the
     * picker opens again, so an older folder is never recorded after a newer one (PickerReadArchitectureTest).
     * It runs on lasting work in its turn ([recordFolderPickInTurn]): leaving the screen never cuts it.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen onDirectorySelected: suspend (SaveLocation) -> Unit,
    /** What the folder is for: whether it must take a write and whether its grant is kept (no default). */
    use: FolderUse,
    preferredFileManagerPackage: String? = null
): () -> Unit {
    val launch = rememberPurposeDirectoryPickerLauncher(
        onDirectorySelected = { location, _ -> onDirectorySelected(location) },
        use = { use },
        preferredFileManagerPackage = preferredFileManagerPackage,
    )
    return remember(launch) { { val _ = launch(null) } }
}

/**
 * As [rememberDirectoryPickerLauncher], opened with what it is for: the purpose is saved with the wait for the other
 * app (it outlives the screen being made again and the process ending) and comes back with the folder. A second
 * opening while one is waited for keeps the first one's purpose, and answers so ([FolderPickerOpening]). What a pick is for is never kept in screen state.
 */
@Composable
fun rememberPurposeDirectoryPickerLauncher(
    /** As [rememberDirectoryPickerLauncher]'s, with the purpose the picker was opened with. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen onDirectorySelected: suspend (SaveLocation, purpose: String?) -> Unit,
    /** What the folder is for, from the purpose it came back with (no default; see [FolderUse]). */
    use: (purpose: String?) -> FolderUse,
    preferredFileManagerPackage: String? = null
): (purpose: String?) -> FolderPickerOpening {
    val context = pickerHostContext(LocalContext.current)
    val coroutineScope = rememberCoroutineScope()
    val profileController by rememberUpdatedState(LocalExperienceProfileUiController.current)
    val reads = remember(coroutineScope) { com.valoser.futacha.shared.util.LatestPickedRead(coroutineScope) }
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    if (context !is Activity) {
        return rememberNewestCall { _ ->
            Logger.w("DirectoryPicker", "ActivityResultRegistryOwner is unavailable; directory picker is disabled")
            android.widget.Toast.makeText(
                context,
                "この画面ではフォルダ選択を起動できません",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            FolderPickerOpening.NOT_SHOWN
        }
    }

    fun handlePickedFolder(uri: android.net.Uri, session: ExperienceProfileSessionToken, purpose: String?) {
        if (isActivityUnavailable(context)) {
            Logger.w("DirectoryPicker", "Ignoring picker result because Activity is unavailable")
            return
        }
        reads.start { isLatest ->
            fun wanted() = !isActivityUnavailable(context) && isExperienceProfileSessionCurrent(session, profileController) && isLatest()
            val pick = acceptPickedFolder(
                uri = uri.toString(),
                isTree = android.provider.DocumentsContract.isTreeUri(uri),
                use = use(purpose),
                grants = appGrants,
                system = AndroidGrantSystem(context.contentResolver),
                probe = { folderWriteCheck(context, uri) },
                stillWanted = { wanted() },
                record = { location ->
                    val recorded = recordFolderPickInTurn(lastingWork, folderPickRecords, stillWanted = { wanted() }) {
                        onDirectorySelected(location, purpose)
                    }
                    recorded.exceptionOrNull()?.let { failure ->
                        Logger.e("DirectoryPicker", "Failed to record the picked folder", failure)
                        android.widget.Toast.makeText(context, "フォルダを設定に記録できませんでした", android.widget.Toast.LENGTH_LONG).show()
                    }
                },
            )
            if (pick is FolderPick.GrantNotKept) Logger.e("DirectoryPicker", "Failed to keep the folder's grant", pick.error)
            folderPickMessage(pick)?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
        }
    }

    val customLauncher = com.valoser.futacha.shared.mode.rememberPurposeResultLauncher(
        contract = StartForOkResult()
    ) { data, session, purpose ->
        val uri = data?.data ?: return@rememberPurposeResultLauncher
        handlePickedFolder(uri, session, purpose)
    }

    val defaultLauncher = com.valoser.futacha.shared.mode.rememberPurposeResultLauncher(OpenDocumentTree()) { uri, session, purpose ->
        if (uri != null) handlePickedFolder(uri, session, purpose)
    }

    return rememberNewestCall { purpose ->
        reads.cancel()
        if (preferredFileManagerPackage != null) {
            // 端末によっては OPEN_DOCUMENT_TREE を持たず、OPEN_DOCUMENT でディレクトリを返すファイラーもあるため二段階で試す
            val intents = listOf(
                Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    setPackage(preferredFileManagerPackage)
                    addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                },
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    setPackage(preferredFileManagerPackage)
                    addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
            )
            // Either way a picker of this launcher shows: no other is tried.
            var opening: FolderPickerOpening? = null
            intents.forEach { intent ->
                if (opening != null) return@forEach
                try {
                    opening = folderPickerOpening(customLauncher.launch(intent, purpose))
                } catch (e: Exception) {
                    Logger.e("DirectoryPicker", "Failed to launch preferred file manager: $preferredFileManagerPackage with ${intent.action}", e)
                }
            }
            // Fallback to default launcher
            opening ?: folderPickerOpening(openPickerOrNotify(
                context,
                defaultLauncher,
                null,
                "fallback directory picker",
                "フォルダ選択に対応したアプリがありません",
                purpose = purpose
            ))
        } else {
            folderPickerOpening(openPickerOrNotify(
                context,
                defaultLauncher,
                null,
                "directory picker",
                "フォルダ選択に対応したアプリがありません",
                purpose = purpose
            ))
        }
    }
}

/**
 * Inside a dialog (the あいもげ write prompt, the あぷ小 sheet, ...) LocalContext is a
 * wrapper around the Activity, not the Activity itself. The pickers used to refuse to
 * start there with "この画面では添付ピッカーを起動できません" (thread 01a1cd5d #52-#55).
 */
internal tailrec fun pickerHostContext(context: Context): Context = when (context) {
    is Activity -> context
    is android.content.ContextWrapper -> {
        val base = context.baseContext
        if (base == null || base === context) context else pickerHostContext(base)
    }
    else -> context
}

private fun isActivityUnavailable(activity: Activity): Boolean {
    return activity.isFinishing || activity.isDestroyed
}

/** The picked folder's write check, as [boundedFolderProbe] runs it. */
private suspend fun folderWriteCheck(context: android.content.Context, treeUri: android.net.Uri): Boolean? =
    boundedFolderProbe { canWriteToDocumentTree(context, treeUri) }

/**
 * DocumentTree URI に書き込み可能かテスト
 */
private fun canWriteToDocumentTree(context: android.content.Context, treeUri: android.net.Uri): Boolean {
    var probe: DocumentFile? = null
    return try {
        val docFile = DocumentFile.fromTreeUri(context, treeUri) ?: return false
        probe = docFile.createFile("text/plain", ".futacha_write_probe") ?: return false
        val output = context.contentResolver.openOutputStream(probe.uri)
        if (output == null) {
            Logger.w("DirectoryPicker", "Failed to open output stream for DocumentTree probe: $treeUri")
            return false
        }
        output.use {
            it.write("ok".toByteArray())
            it.flush()
        }
        true
    } catch (e: Exception) {
        Logger.e("DirectoryPicker", "Failed to write test file to DocumentTree $treeUri", e)
        false
    } finally {
        // Delete the probe on every path, including a failed write, so a
        // rejected folder is not left with a stray file.
        probe?.let { created ->
            val deleted = runCatching { created.delete() }.getOrDefault(false)
            if (!deleted) {
                Logger.w("DirectoryPicker", "Failed to delete test file from DocumentTree $treeUri")
            }
        }
    }
}

