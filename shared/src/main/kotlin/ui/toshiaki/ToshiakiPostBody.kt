@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.util.ScrollableToolbarRow
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.classic.takeWithoutSplittingSurrogatePair
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.classicToolbarShowsOverflow
import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.classic.classicPreferenceValue
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.TextFieldColors
import com.valoser.futacha.shared.ui.picker.ClipboardImagePasteState
import com.valoser.futacha.shared.util.StateRef
@Composable
internal fun ToshiakiPostBody(
    acceptAttachment: (ImageData) -> Unit,
    postDraft: ToshiakiPostDraftState,
    attachmentCommandFn: (Boolean) -> Unit,
    postSending: ToshiakiPostSendState,
    attachmentWork: ToshiakiAttachmentWork,
    clipboardPaste: ClipboardImagePasteState,
    comment: String,
    commentState: TextFieldState,
    editedDraftFields: MutableSet<ToshiakiPostDraftField>,
    focusRequester: FocusRequester,
    formScrollState: ScrollState,
    isBuild: Boolean,
    launchMultiplePicker: (() -> Unit)?,
    launchVideoPreview: (ImageData) -> Unit,
    leaveFn: () -> Unit,
    onToolbarEdit: () -> Unit,
    openHelpFn: () -> Unit,
    overflowOpenRef: StateRef<Boolean>,
    palette: ToshiakiPalette,
    pasteImage: () -> Unit,
    postTextFieldColors: TextFieldColors,
    postingCapabilitiesRef: StateRef<BoardPostingCapabilities>,
    preferences: Map<String, String>,
    resolvedPostActions: Map<String, () -> Unit>,
    tab: ClassicTab,
    toolbarItemsRef: StateRef<List<ClassicToolbarItem>>,
    toolbarOverflowOpenRef: StateRef<Boolean>,
    upsUploadCommandFn: (Boolean) -> Unit,
) {
    var attachment by postDraft.attachmentState
    var attachmentPreviewOpen by postSending.attachmentPreviewOpenState
    var deleteKey by postDraft.deleteKeyState
    var draftLoadFailed by postDraft.draftLoadFailedState
    var draftLoaded by postDraft.draftLoadedState
    var email by postDraft.emailState
    var message by postSending.messageState
    var name by postDraft.nameState
    var openingHelp by postSending.openingHelpState
    var overflowOpen by overflowOpenRef
    var pendingCompression by postSending.pendingCompressionState
    var postingCapabilities by postingCapabilitiesRef
    var sending by postSending.sendingState
    var subject by postDraft.subjectState
    var toolbarItems by toolbarItemsRef
    var toolbarOverflowOpen by toolbarOverflowOpenRef
    var upsUploadInProgress by postSending.upsUploadInProgressState
    fun attachmentCommand(explicitChooser: Boolean = false) = attachmentCommandFn(explicitChooser)
    fun leave() = leaveFn()
    fun openHelp() = openHelpFn()
    fun upsUploadCommand(explicitChooser: Boolean = false) = upsUploadCommandFn(explicitChooser)
    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = SecondaryBackground,
            topBar = {
                TopAppBar(
                    expandedHeight = 56.dp,
                    title = { Text(if (isBuild) "スレ立て" else tab.title.ifBlank { "No.${tab.threadNo}" },
                        fontSize = (preferences.classicPreferenceValue("thread", "threadTitleFontSize", "スレッドのタイトルの文字サイズ")
                            ?.toIntOrNull()?.coerceIn(12, 20) ?: 20).sp,
                        maxLines = 1, modifier = Modifier.padding(start = 16.dp).testTag("compat-post-thread-title")) },
                    navigationIcon = {
                        IconButton(onClick = ::leave) { Icon(Icons.Filled.ArrowBack, contentDescription = "戻る") }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { overflowOpen = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "その他")
                            }
                            DropdownMenu(
                                expanded = overflowOpen,
                                onDismissRequest = { overflowOpen = false },
                                shape = RoundedCornerShape(2.dp),
                                containerColor = toshiakiPopupSurface(LocalCompatibilityPalette.current),
                                tonalElevation = 0.dp,
                                shadowElevation = 8.dp
                            ) {
                                DropdownMenuItem(text = { Text("画像を貼り付け") }, enabled = !sending && !attachmentWork.busy && !upsUploadInProgress && !clipboardPaste.busy, colors = toshiakiMenuItemColors(), onClick = { overflowOpen = false; pasteImage() })
                                launchMultiplePicker?.let { launch ->
                                    DropdownMenuItem(text = { Text(TOSHIAKI_MULTI_PICK_LABEL) }, enabled = !sending && !attachmentWork.busy && !upsUploadInProgress,
                                        colors = toshiakiMenuItemColors(), onClick = { overflowOpen = false; launch() })
                                }
                                DropdownMenuItem(text = { Text("ツールバー編集") }, colors = toshiakiMenuItemColors(), onClick = { overflowOpen = false; onToolbarEdit() })
                                DropdownMenuItem(text = { Text("ヘルプ") },
                                    enabled = (draftLoaded || draftLoadFailed) && !sending && !attachmentWork.busy && !upsUploadInProgress &&
                                        !clipboardPaste.busy && pendingCompression == null && !openingHelp,
                                    colors = toshiakiMenuItemColors(), onClick = ::openHelp)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = SecondaryTeal,
                        titleContentColor = SecondaryChromeContent,
                        navigationIconContentColor = SecondaryChromeContent,
                        actionIconContentColor = SecondaryChromeContent
                    )
                )
            }
        ) { padding ->
        Column(
            // The bottom bar is drawn over the form above the keyboard. Shrink the
            // scroll viewport by the keyboard and the bar so the comment's caret is
            // brought above the bar, not under it (it hid from line 18).
            modifier = Modifier.fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .padding(bottom = 40.dp)
                .verticalScroll(formScrollState)
                .padding(horizontal = 10.dp, vertical = 0.dp)
        ) {
            com.valoser.futacha.shared.ui.board.IncomingSharedAttachmentButton(enabled = !sending, onAttach = { acceptAttachment(it); true })
            // Keep the compact reference app spacing while retaining enough vertical
            // room for the label, baseline and IME text.  A fixed 45dp box
            // clips the glyphs on current Material3 fonts.
            Spacer(Modifier.height(15.dp))
            // PostResponseActivity puts the comment first, then the byte count,
            // name/mail, sage, subject and delete key. The shared form used to
            // place these in a modern create/reply order and showed a large empty
            // comment box, which was visibly different on the reference app.
            TextField(
                state = commentState,
                outputTransformation = com.valoser.futacha.shared.ui.board.rememberImeClauseHighlight(commentState),
                inputTransformation = remember(commentState) {
                    androidx.compose.foundation.text.input.InputTransformation {
                        if (changes.changeCount > 0) editedDraftFields.add(ToshiakiPostDraftField.COMMENT)
                        if (length > TOSHIAKI_POST_COMMENT_MAX_CHARS) {
                            replace(TOSHIAKI_POST_COMMENT_MAX_CHARS, length, "")
                        }
                    }
                },
                label = { Text("コメント", modifier = Modifier.offset(x = (-12).dp)) },
                lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.MultiLine(1, Int.MAX_VALUE),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .focusRequester(focusRequester)
                    .testTag("compat-post-comment-field"),
                colors = postTextFieldColors
            )
            Spacer(Modifier.height(5.dp))
            // The reference form displays an empty form as one line in both
            // reply and thread-creation modes.
            val lineCount = toshiakiPostLineCount(comment, emptyIsOneLine = !isBuild)
            // Counting needs a Shift_JIS round trip of the whole comment. Run
            // it once per edit off the main thread (iOS encoding is slow for
            // long texts); the first value is computed synchronously so the
            // label never flashes an empty count.
            var byteCount by remember { mutableIntStateOf(toshiakiPostShiftJisByteCount(comment)) }
            LaunchedEffect(comment) {
                byteCount = withContext(AppDispatchers.textAnnotation) {
                    toshiakiPostShiftJisByteCount(comment)
                }
            }
            Text(
                "${lineCount}行 ${byteCount}バイト",
                fontSize = 14.sp,
                color = if (lineCount > 15 || byteCount > 1000) Color.Red else Color.Unspecified,
                modifier = Modifier.height(18.dp).padding(horizontal = 4.dp)
            )
            Spacer(Modifier.height(25.dp))
            attachment?.let { selected ->
                ToshiakiPostAttachmentPreview(
                    attachment = selected.image,
                    onImagePreview = { attachmentPreviewOpen = true },
                    onVideoPreview = { launchVideoPreview(selected.image) }
                )
            }
            if (postingCapabilities.nameAllowed) com.valoser.futacha.shared.ui.board.ImeTextField(
                name,
                { editedDraftFields.add(ToshiakiPostDraftField.NAME); name = it.takeWithoutSplittingSurrogatePair(TOSHIAKI_POST_NAME_MAX_CHARS) },
                label = { Text("おなまえ", modifier = Modifier.offset(x = (-12).dp)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("compat-post-name-field"),
                colors = postTextFieldColors
            )
            Spacer(Modifier.height(10.dp))
            com.valoser.futacha.shared.ui.board.ImeTextField(
                email,
                { editedDraftFields.add(ToshiakiPostDraftField.EMAIL); email = it.takeWithoutSplittingSurrogatePair(TOSHIAKI_POST_EMAIL_MAX_CHARS) },
                label = { Text("メール", modifier = Modifier.offset(x = (-12).dp)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                colors = postTextFieldColors
            )
            Spacer(Modifier.height(5.dp))
            Row(
                modifier = Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(Modifier.weight(1f))
                toshiakiPostMailPresets(isBuild).forEach { preset ->
                    val selected = when (preset) {
                        "sage" -> toshiakiSecondarySageTokenRegex.containsMatchIn(email)
                        else -> email == applyCompatMailPreset("", preset, isBuild)
                    }
                    Text(
                        preset,
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                        color = palette.uiPrimaryText,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier
                            .width(80.dp)
                            .fillMaxHeight()
                            .clickable {
                                editedDraftFields.add(ToshiakiPostDraftField.EMAIL)
                                email = applyCompatMailPreset(email, preset, isBuild)
                            }
                    )
                }
            }
            if (postingCapabilities.subjectAllowed) com.valoser.futacha.shared.ui.board.ImeTextField(
                subject,
                { editedDraftFields.add(ToshiakiPostDraftField.SUBJECT); subject = it.takeWithoutSplittingSurrogatePair(TOSHIAKI_POST_SUBJECT_MAX_CHARS) },
                label = { Text("題名", modifier = Modifier.offset(x = (-12).dp)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                colors = postTextFieldColors
            )
            Spacer(Modifier.height(10.dp))
            TextField(
                value = deleteKey,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrectEnabled = false),
                onValueChange = { editedDraftFields.add(ToshiakiPostDraftField.DELETE_KEY); deleteKey = it.take(TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH) },
                label = { Text("削除キー", modifier = Modifier.offset(x = (-12).dp)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("compat-post-delete-key"),
                colors = postTextFieldColors
            )
        }
        }
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().imePadding()
                .background(SecondaryTeal).navigationBarsPadding()
                .testTag("compat-post-bottom-bar")
        ) {
            ScrollableToolbarRow(
                itemCount = toolbarItems.count { it.active } + if (classicToolbarShowsOverflow(ClassicToolbarSurface.POST, toolbarItems)) 1 else 0,
                modifier = Modifier.fillMaxWidth().requiredHeight(40.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                toolbarItems.filter(ClassicToolbarItem::active).sortedBy(ClassicToolbarItem::position).forEach { item ->
                    Box(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        if (item.key == "attach") {
                            Box(
                                modifier = Modifier.fillMaxSize().combinedClickable(
                                    enabled = !sending && !attachmentWork.busy && !upsUploadInProgress && !clipboardPaste.busy,
                                    onClick = { attachmentCommand() },
                                    onLongClick = { attachmentCommand(explicitChooser = true) }
                                ),
                                contentAlignment = Alignment.Center
                            ) {
                                ToshiakiToolbarArtworkIcon(
                                    artwork = secondaryToolbarIcon(
                                        ClassicToolbarSurface.POST,
                                        if (attachment == null) item.key else "attach_clear"
                                    ),
                                    contentDescription = toshiakiPostAttachmentToolbarLabel(attachment != null),
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                        .testTag("compat-post-toolbar-icon-${item.key}")
                                )
                            }
                        } else if (item.key == "sio") {
                            Box(
                                modifier = Modifier.fillMaxSize().combinedClickable(
                                    enabled = !sending && !attachmentWork.busy && !upsUploadInProgress && !clipboardPaste.busy,
                                    onClick = { upsUploadCommand() },
                                    onLongClick = { upsUploadCommand(explicitChooser = true) }
                                ),
                                contentAlignment = Alignment.Center
                            ) {
                                ToshiakiToolbarArtworkIcon(
                                    artwork = secondaryToolbarIcon(ClassicToolbarSurface.POST, item.key),
                                    contentDescription = toshiakiToolbarLabel(ClassicToolbarSurface.POST, item.key),
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                        .testTag("compat-post-toolbar-icon-${item.key}")
                                )
                            }
                        } else {
                            IconButton(
                                onClick = { resolvedPostActions[item.key]?.invoke() },
                                enabled = !sending && !attachmentWork.busy && !upsUploadInProgress && !clipboardPaste.busy
                            ) {
                                if (item.key == "send" && sending) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White)
                                } else {
                                    ToshiakiToolbarArtworkIcon(
                                        artwork = secondaryToolbarIcon(ClassicToolbarSurface.POST, item.key),
                                        contentDescription = toshiakiToolbarLabel(ClassicToolbarSurface.POST, item.key),
                                        tint = Color.White,
                                        modifier = Modifier.size(24.dp)
                                            .testTag("compat-post-toolbar-icon-${item.key}")
                                    )
                                }
                            }
                        }
                    }
                }
                if (classicToolbarShowsOverflow(ClassicToolbarSurface.POST, toolbarItems)) {
                    IconButton(onClick = { toolbarOverflowOpen = true }, modifier = Modifier.weight(1f)) {
                        ToshiakiToolbarArtworkIcon(
                            artwork = secondaryToolbarIcon(ClassicToolbarSurface.POST, "other"),
                            contentDescription = "その他",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp).testTag("compat-post-toolbar-icon-other")
                        )
                    }
                }
            }
        }
        message?.let { transientMessage ->
            Text(
                text = transientMessage,
                color = Color.White,
                fontSize = 13.sp,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().imePadding()
                    .navigationBarsPadding()
                    .padding(bottom = 40.dp)
                    .background(Color(0xFF646464))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }
        if (sending || upsUploadInProgress || openingHelp) {
            // WaitingDialogFragment is a real non-cancelable dialog in both
            // reference app. A plain overlay leaves Android's parent host
            // BackHandler able to win during a busy frame and close the post
            // screen while the request is still active.
            FutachaAppLockAwareWindow { Dialog(
                onDismissRequest = {},
                properties = DialogProperties(
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false,
                    usePlatformDefaultWidth = false
                )
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.32f))
                        .clickable(onClick = {})
                        .testTag("compat-post-waiting-dialog"),
                    contentAlignment = Alignment.Center
                ) {
                    ToshiakiLoadingIndicator(
                        style = preferences.classicPreferenceValue(
                            "design", "designLoading", "ローディング"
                        ),
                        modifier = Modifier,
                        size = 50.dp
                    )
                }
            } }
        }
    }
}
