package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandOutcome
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.board.catalog.resolveInitialCatalogMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class FutachaAiCommandRouterTest {
    @Test
    fun bridgeCommandLaunchPolicyOnlyRunsHistoryRefreshAsynchronously() {
        assertTrue(shouldLaunchAiCommandFromBridge(FutachaAiCommand(FutachaAiAction.RefreshHistory)))
        assertFalse(shouldLaunchAiCommandFromBridge(FutachaAiCommand(FutachaAiAction.OpenBoardList)))
        assertFalse(shouldLaunchAiCommandFromBridge(FutachaAiCommand(FutachaAiAction.OpenThread)))
    }

    @Test
    fun disabledAiCommandsRejectAppOperationsButAllowSettings() {
        runBlocking {
            val harness = RouterHarness(isAiCommandEnabled = false)

            val rejected = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.EnablePrivacyFilter),
                inputs = harness.inputs()
            )
            val allowed = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.OpenGlobalSettings),
                inputs = harness.inputs()
            )
            val fileManagerSettings = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.OpenFileManagerSettings),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(rejected)
            assertIs<FutachaAiCommandOutcome.Completed>(allowed)
            assertIs<FutachaAiCommandOutcome.Completed>(fileManagerSettings)
        }
    }

    @Test
    fun disabledAiCommandsAllowSafeWearAndWatchOsCommands() {
        runBlocking {
            val harness = RouterHarness(isAiCommandEnabled = false)

            val openBoard = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenBoard,
                    parameters = mapOf("boardId" to "b"),
                    source = "wear-os"
                ),
                inputs = harness.inputs()
            )
            val watchOsOpenBoard = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenBoard,
                    parameters = mapOf("boardId" to "b"),
                    source = "watchos"
                ),
                inputs = harness.inputs()
            )
            val openThread = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenThread,
                    parameters = mapOf(
                        "boardId" to "b",
                        "boardUrl" to "https://may.2chan.net/b/",
                        "threadId" to "123"
                    ),
                    source = "wear-os"
                ),
                inputs = harness.inputs()
            )
            val readAloud = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.StartThreadReadAloud,
                    parameters = mapOf(
                        "boardId" to "b",
                        "boardUrl" to "https://may.2chan.net/b/",
                        "threadId" to "123"
                    ),
                    source = "wear-os"
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(openBoard)
            assertIs<FutachaAiCommandOutcome.Completed>(watchOsOpenBoard)
            assertIs<FutachaAiCommandOutcome.Completed>(openThread)
            assertIs<FutachaAiCommandOutcome.Failed>(readAloud)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals("123", harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun disabledAiCommandsStillRejectNonWearAndUnsafeWearCommands() {
        runBlocking {
            val harness = RouterHarness(isAiCommandEnabled = false)

            val nonWearOpenBoard = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenBoard,
                    parameters = mapOf("boardId" to "b"),
                    source = "app-function"
                ),
                inputs = harness.inputs()
            )
            val unsafeWearCommand = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.EnablePrivacyFilter,
                    source = "wear-os"
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(nonWearOpenBoard)
            assertIs<FutachaAiCommandOutcome.Failed>(unsafeWearCommand)
        }
    }

    @Test
    fun confirmRiskCommandReturnsConfirmationBeforeExecution() {
        runBlocking {
            val harness = RouterHarness(
                navigationState = FutachaNavigationState(
                    selectedBoardId = "b",
                    selectedThreadId = "123"
                )
            )

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.SaveCurrentThread),
                inputs = harness.inputs()
            )

            val confirmation = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(outcome)
            assertEquals(FutachaAiAction.SaveCurrentThread, confirmation.request.command.action)
            assertTrue(confirmation.request.message.contains("スレ保存"))
        }
    }

    @Test
    fun addBoardConfirmationExplainsBoardListChange() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("name" to "新板", "url" to "https://may.2chan.net/img/")
                ),
                inputs = harness.inputs()
            )

            val confirmation = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(outcome)
            assertTrue(confirmation.request.message.contains("板リスト"))
        }
    }

    // S4-2: a link-sourced confirmation names the values it will store.
    @Test
    fun linkAddBoardConfirmationShowsTheUrlNameAndLinkOrigin() {
        runBlocking {
            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("name" to "外部板", "url" to "https://evil.example/b/"),
                    source = "platform"
                ),
                inputs = RouterHarness().inputs()
            )

            val message = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(outcome).request.message
            assertTrue(message.contains("URL: 「https://evil.example/b/」"), message)
            assertTrue(message.contains("板名: 「外部板」"), message)
            assertTrue(message.contains("外部のリンク"), message)
        }
    }

    @Test
    fun linkSettingConfirmationsShowTheResolvedBoardModeAndWord() {
        runBlocking {
            val harness = RouterHarness(navigationState = FutachaNavigationState(selectedBoardId = "b"))
            val mode = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(
                executeFutachaAiCommand(
                    command = FutachaAiCommand(
                        FutachaAiAction.SetCatalogMode,
                        mapOf("mode" to CatalogMode.entries.last().name),
                        source = "platform"
                    ),
                    inputs = harness.inputs()
                )
            ).request.message
            assertTrue(mode.contains("板: 「二次元裏」"), mode)
            assertTrue(mode.contains("モード: 「${CatalogMode.entries.last().label}」"), mode)

            val ng = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(
                executeFutachaAiCommand(
                    command = FutachaAiCommand(FutachaAiAction.AddNgWord, mapOf("word" to "荒らし"), source = "platform"),
                    inputs = harness.inputs()
                )
            ).request.message
            assertTrue(ng.contains("NGワード: 「荒らし」"), ng)
        }
    }

    @Test
    fun assistantConfirmationDoesNotClaimAnExternalLink() {
        runBlocking {
            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("name" to "新板", "url" to "https://may.2chan.net/img/"),
                    source = "android-app-functions"
                ),
                inputs = RouterHarness().inputs()
            )
            val message = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(outcome).request.message
            assertTrue(message.contains("URL: 「https://may.2chan.net/img/」"), message)
            assertFalse(message.contains("外部のリンク"), message)
        }
    }

    @Test
    fun confirmedSaveThreadNavigatesToRequestedThread() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.SaveThread,
                    parameters = mapOf("board" to "b", "thread" to "123")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals("123", harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun openBoardResolvesBoardUrlAlias() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenBoard,
                    parameters = mapOf("boardUrl" to "https://may.2chan.net/b/")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
        }
    }

    @Test
    fun openBoardResolvesLinkAlias() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenBoard,
                    parameters = mapOf("link" to "https://may.2chan.net/b/")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
        }
    }

    @Test
    fun openBoardResolvesCatalogUrlWithQuery() {
        runBlocking {
            val harness = RouterHarness(
                boards = listOf(board(url = "https://may.2chan.net/b/futaba.php"))
            )

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenBoard,
                    parameters = mapOf("url" to "https://may.2chan.net/b/futaba.php?mode=cat&sort=3")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
        }
    }

    @Test
    fun confirmedSaveThreadAcceptsThreadUrlAlias() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.SaveThread,
                    parameters = mapOf("threadUrl" to "https://may.2chan.net/b/res/123.htm")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals("123", harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun openThreadUrlResolvesBoardWithFutabaPhpUrl() {
        runBlocking {
            val harness = RouterHarness(
                boards = listOf(board(url = "https://may.2chan.net/b/futaba.php"))
            )

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenThreadFromUrl,
                    parameters = mapOf("url" to "https://may.2chan.net/b/res/123.htm")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals("123", harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun openThreadUrlAcceptsResPathWithoutHtmlExtension() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenThreadFromUrl,
                    parameters = mapOf("url" to "https://may.2chan.net/b/res/123")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals("123", harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun openThreadAcceptsLinkAlias() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenThreadFromUrl,
                    parameters = mapOf("link" to "https://may.2chan.net/b/res/123.htm")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals("123", harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun openThreadAcceptsNoAlias() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.OpenThread,
                    parameters = mapOf("board" to "b", "no" to "123")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals("123", harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun currentThreadCommandDoesNotUseSavedThreadsSelectionAsActiveThread() {
        runBlocking {
            val harness = RouterHarness(
                navigationState = FutachaNavigationState(
                    selectedBoardId = "b",
                    selectedThreadId = "123",
                    isSavedThreadsVisible = true
                )
            )

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.SaveCurrentThread),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(outcome)
            assertTrue(harness.navigationState.isSavedThreadsVisible)
        }
    }

    @Test
    fun setCatalogModePersistsModeAndSelectsBoard() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.SetCatalogMode,
                    parameters = mapOf("board" to "b", "value" to "New")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            // Under the board's shared key, where the catalog screen reads it (D-B1); the board id is not written.
            val modes = harness.stateStore.catalogModes.first()
            assertEquals(CatalogMode.New, modes[compatBoardKey("https://may.2chan.net/b/")])
            assertEquals(CatalogMode.New, resolveInitialCatalogMode("b", modes, "https://may.2chan.net/b/"))
            assertFalse("b" in modes)
            assertEquals("b", harness.navigationState.selectedBoardId)
        }
    }

    @Test
    fun setCatalogModeAcceptsSortAlias() {
        runBlocking {
            val harness = RouterHarness(
                navigationState = FutachaNavigationState(selectedBoardId = "b")
            )

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.SetCatalogMode,
                    parameters = mapOf("sort" to "many")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            // Under the board's shared key, where the catalog screen reads it (D-B1); the board id is not written.
            val modes = harness.stateStore.catalogModes.first()
            assertEquals(CatalogMode.Many, modes[compatBoardKey("https://may.2chan.net/b/")])
            assertEquals(CatalogMode.Many, resolveInitialCatalogMode("b", modes, "https://may.2chan.net/b/"))
            assertFalse("b" in modes)
            assertEquals("b", harness.navigationState.selectedBoardId)
        }
    }

    @Test
    fun searchCatalogSelectsBoardWithoutRequiringThread() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.SearchCatalog,
                    parameters = mapOf("board" to "b", "query" to "注目")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.NeedsForeground>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals(null, harness.navigationState.selectedThreadId)
            assertFalse(harness.navigationState.isSavedThreadsVisible)
        }
    }

    @Test
    fun searchCatalogAcceptsKeywordAlias() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.SearchCatalog,
                    parameters = mapOf("board" to "b", "keyword" to "注目")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.NeedsForeground>(outcome)
            assertTrue(outcome.message.contains("注目"))
        }
    }

    @Test
    fun addWatchWordAppendsDistinctValue() {
        runBlocking {
            val harness = RouterHarness()

            executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddWatchWord,
                    parameters = mapOf("word" to "注目")
                ),
                inputs = harness.inputs()
            )
            executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddWatchWord,
                    parameters = mapOf("word" to "注目")
                ),
                inputs = harness.inputs()
            )

            assertEquals(listOf("注目"), harness.stateStore.watchWords.first())
        }
    }

    @Test
    fun openSavedThreadsSelectsSavedThreadsDestination() {
        runBlocking {
            val repository = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = "manual")
            val harness = RouterHarness(
                savedThreadRepository = repository,
                navigationState = FutachaNavigationState(
                    selectedBoardId = "b",
                    selectedThreadId = "123"
                )
            )

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.OpenSavedThreads),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals(null, harness.navigationState.selectedBoardId)
            assertEquals(null, harness.navigationState.selectedThreadId)
            assertTrue(harness.navigationState.isSavedThreadsVisible)
        }
    }

    @Test
    fun openSavedThreadsFailsWhenRepositoryIsUnavailable() {
        runBlocking {
            val harness = RouterHarness()

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.OpenSavedThreads),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(outcome)
            assertFalse(harness.navigationState.isSavedThreadsVisible)
        }
    }

    @Test
    fun openHistoryDrawerKeepsCurrentThreadDestinationWhenAvailable() {
        runBlocking {
            val harness = RouterHarness(
                navigationState = FutachaNavigationState(
                    selectedBoardId = "b",
                    selectedThreadId = "123"
                )
            )

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.OpenHistoryDrawer),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.NeedsForeground>(outcome)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals("123", harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun openHistoryDrawerReturnsFromSavedThreadsToBoardManagement() {
        runBlocking {
            val harness = RouterHarness(
                navigationState = FutachaNavigationState(isSavedThreadsVisible = true)
            )

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.OpenHistoryDrawer),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.NeedsForeground>(outcome)
            assertFalse(harness.navigationState.isSavedThreadsVisible)
            assertEquals(null, harness.navigationState.selectedBoardId)
            assertEquals(null, harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun openCookieManagementReturnsFromSavedThreadsToBoardManagement() {
        runBlocking {
            val harness = RouterHarness(
                navigationState = FutachaNavigationState(isSavedThreadsVisible = true)
            )

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.OpenCookieManagement),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertFalse(harness.navigationState.isSavedThreadsVisible)
            assertEquals(null, harness.navigationState.selectedBoardId)
            assertEquals(null, harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun openCookieManagementFailsWhenRepositoryIsUnavailable() {
        runBlocking {
            val harness = RouterHarness(
                navigationState = FutachaNavigationState(isSavedThreadsVisible = true),
                isCookieManagementAvailable = false
            )

            val outcome = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.OpenCookieManagement),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(outcome)
            assertTrue(harness.navigationState.isSavedThreadsVisible)
        }
    }

    @Test
    fun privacyAndBackgroundRefreshCommandsPersistToggles() {
        runBlocking {
            val harness = RouterHarness()

            executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.EnablePrivacyFilter),
                inputs = harness.inputs()
            )
            executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.EnableBackgroundRefresh),
                inputs = harness.inputs()
            )

            assertTrue(harness.stateStore.isPrivacyFilterEnabled.first())
            assertTrue(harness.stateStore.isBackgroundRefreshEnabled.first())

            executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.DisablePrivacyFilter),
                inputs = harness.inputs()
            )
            executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.DisableBackgroundRefresh),
                inputs = harness.inputs()
            )

            assertFalse(harness.stateStore.isPrivacyFilterEnabled.first())
            assertFalse(harness.stateStore.isBackgroundRefreshEnabled.first())
        }
    }

    @Test
    fun aiFeatureToggleCommandsPersistToggles() {
        runBlocking {
            val harness = RouterHarness()

            executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.EnableThreadSummaryMode),
                inputs = harness.inputs()
            )
            executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.EnableAiPostFilter),
                inputs = harness.inputs()
            )

            assertTrue(harness.stateStore.isThreadSummaryModeEnabled.first())
            assertTrue(harness.stateStore.isAiPostFilterEnabled.first())

            executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.DisableThreadSummaryMode),
                inputs = harness.inputs()
            )
            executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.DisableAiPostFilter),
                inputs = harness.inputs()
            )

            assertFalse(harness.stateStore.isThreadSummaryModeEnabled.first())
            assertFalse(harness.stateStore.isAiPostFilterEnabled.first())
        }
    }

    @Test
    fun addNgWordAndHeaderAppendDistinctValues() {
        runBlocking {
            val harness = RouterHarness()

            executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddNgWord,
                    parameters = mapOf("word" to "spam")
                ),
                inputs = harness.inputs()
            )
            executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddNgWord,
                    parameters = mapOf("query" to "SPAM")
                ),
                inputs = harness.inputs()
            )
            executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddNgHeader,
                    parameters = mapOf("header" to "ID:abcd")
                ),
                inputs = harness.inputs()
            )

            assertEquals(listOf("spam"), harness.stateStore.ngWords.first())
            assertEquals(listOf("ID:abcd"), harness.stateStore.ngHeaders.first())
        }
    }

    @Test
    fun confirmedDeleteHistoryEntryRemovesMatchedHistory() {
        runBlocking {
            val autoRepository = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = "auto")
            autoRepository.addThreadToIndex(savedThread(threadId = "123", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            val harness = RouterHarness(autoSavedThreadRepository = autoRepository)
            harness.stateStore.setHistory(harness.history)

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.DeleteHistoryEntry,
                    parameters = mapOf("board" to "b", "thread" to "123")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals(emptyList(), harness.stateStore.history.first())
            assertFalse(autoRepository.threadExists("123", "b"))
        }
    }

    @Test
    fun confirmedDeleteHistoryEntryRejectsAmbiguousThreadId() {
        runBlocking {
            val boards = listOf(
                board(id = "b", url = "https://may.2chan.net/b/"),
                board(id = "img", url = "https://may.2chan.net/img/")
            )
            val history = listOf(
                historyEntry(threadId = "999", boardId = "b", boardUrl = "https://may.2chan.net/b/"),
                historyEntry(threadId = "999", boardId = "img", boardUrl = "https://may.2chan.net/img/")
            )
            val harness = RouterHarness(
                boards = boards,
                history = history
            )
            harness.stateStore.setHistory(history)

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.DeleteHistoryEntry,
                    parameters = mapOf("thread" to "999")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(outcome)
            assertEquals(history, harness.stateStore.history.first())
        }
    }

    @Test
    fun confirmedClearHistoryAlsoClearsAutoSavedThreads() {
        runBlocking {
            val autoRepository = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = "auto")
            autoRepository.addThreadToIndex(savedThread(threadId = "123", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            autoRepository.addThreadToIndex(savedThread(threadId = "456", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            val harness = RouterHarness(autoSavedThreadRepository = autoRepository)
            harness.stateStore.setHistory(harness.history)

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.ClearHistory),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals(emptyList(), harness.stateStore.history.first())
            assertEquals(emptyList(), autoRepository.getAllThreads())
        }
    }

    @Test
    fun confirmedAddBoardValidatesUrlBeforePersisting() {
        runBlocking {
            val harness = RouterHarness()
            harness.stateStore.setBoards(harness.boards)

            val invalid = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("name" to "invalid", "url" to "may.2chan.net/img")
                ),
                inputs = harness.inputs()
            )
            val duplicate = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("name" to "dup", "url" to "https://may.2chan.net/b/")
                ),
                inputs = harness.inputs()
            )
            val valid = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("name" to "新板", "url" to "https://may.2chan.net/img")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(invalid)
            assertIs<FutachaAiCommandOutcome.Failed>(duplicate)
            assertIs<FutachaAiCommandOutcome.Completed>(valid)
            val boards = harness.stateStore.boards.first()
            assertEquals(2, boards.size)
            assertEquals("https://may.2chan.net/img/futaba.php", boards.last().url)
        }
    }

    @Test
    fun confirmedAddBoardUsesPersistedBoardSnapshotForDuplicateCheck() {
        runBlocking {
            val harness = RouterHarness()
            harness.stateStore.setBoards(
                harness.boards + BoardSummary(
                    id = "img",
                    name = "二次元裏 img",
                    category = "futaba",
                    url = "https://may.2chan.net/img/futaba.php",
                    description = "persisted board"
                )
            )

            val duplicate = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("name" to "dup", "url" to "https://may.2chan.net/img/")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(duplicate)
            assertEquals(2, harness.stateStore.boards.first().size)
        }
    }

    @Test
    fun confirmedAddBoardAcceptsBoardUrlAlias() {
        runBlocking {
            val harness = RouterHarness()
            harness.stateStore.setBoards(harness.boards)

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("name" to "新板", "boardUrl" to "https://may.2chan.net/img/")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("https://may.2chan.net/img/futaba.php", harness.stateStore.boards.first().last().url)
        }
    }

    @Test
    fun confirmedAddBoardAcceptsLinkAlias() {
        runBlocking {
            val harness = RouterHarness()
            harness.stateStore.setBoards(harness.boards)

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("label" to "新板", "link" to "https://may.2chan.net/img/")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals("https://may.2chan.net/img/futaba.php", harness.stateStore.boards.first().last().url)
        }
    }

    @Test
    fun confirmedDeleteBoardRemovesPersistedBoardAndResetsCurrentNavigation() {
        runBlocking {
            val harness = RouterHarness(
                navigationState = FutachaNavigationState(
                    selectedBoardId = "b",
                    selectedThreadId = "123"
                )
            )
            harness.stateStore.setBoards(harness.boards)

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.DeleteBoard,
                    parameters = mapOf("board" to "b")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals(emptyList(), harness.stateStore.boards.first())
            assertEquals(FutachaNavigationState(), harness.navigationState)
        }
    }

    /** A board deletion the store did not save is not reported as done, and the open board stays open. */
    @Test
    fun confirmedDeleteBoardThatIsNotSavedFailsAndKeepsTheBoardOpen() {
        runBlocking {
            val storage = FakePlatformStateStorage()
            val selected = FutachaNavigationState(selectedBoardId = "b", selectedThreadId = "123")
            val harness = RouterHarness(stateStore = AppStateStore(storage), navigationState = selected)
            harness.stateStore.setBoards(harness.boards)
            storage.failBoardsUpdate = true

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(action = FutachaAiAction.DeleteBoard, parameters = mapOf("board" to "b")),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(outcome)
            assertEquals(harness.boards, harness.stateStore.boards.first())
            assertEquals(selected, harness.navigationState)
        }
    }

    /** A board addition the store did not save is not reported as done. */
    @Test
    fun confirmedAddBoardThatIsNotSavedFails() {
        runBlocking {
            val storage = FakePlatformStateStorage()
            val harness = RouterHarness(stateStore = AppStateStore(storage))
            harness.stateStore.setBoards(harness.boards)
            storage.failBoardsUpdate = true

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.AddBoard,
                    parameters = mapOf("name" to "虹裏", "url" to "https://img.2chan.net/b/")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(outcome)
            assertEquals(harness.boards, harness.stateStore.boards.first())
        }
    }

    @Test
    fun confirmedDeleteBoardFailsWhenPersistedBoardIsMissing() {
        runBlocking {
            val harness = RouterHarness()
            harness.stateStore.setBoards(emptyList())

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.DeleteBoard,
                    parameters = mapOf("board" to "b")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(outcome)
            assertEquals(emptyList(), harness.stateStore.boards.first())
        }
    }

    @Test
    fun confirmedDeleteSavedThreadInfersCurrentBoard() {
        runBlocking {
            val repository = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = "manual")
            repository.addThreadToIndex(savedThread(threadId = "123", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            val harness = RouterHarness(
                savedThreadRepository = repository,
                navigationState = FutachaNavigationState(
                    selectedBoardId = "b",
                    selectedThreadId = "123"
                )
            )

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.DeleteSavedThread),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertFalse(repository.threadExists("123", "b"))
        }
    }

    @Test
    fun confirmedDeleteSavedThreadAcceptsPostIdAlias() {
        runBlocking {
            val repository = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = "manual")
            repository.addThreadToIndex(savedThread(threadId = "123", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            val harness = RouterHarness(savedThreadRepository = repository)

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.DeleteSavedThread,
                    parameters = mapOf("board" to "b", "postId" to "123")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertFalse(repository.threadExists("123", "b"))
        }
    }

    @Test
    fun confirmedDeleteSavedThreadRejectsAmbiguousThreadId() {
        runBlocking {
            val repository = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = "manual")
            repository.addThreadToIndex(savedThread(threadId = "999", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            repository.addThreadToIndex(savedThread(threadId = "999", boardId = "img"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            val harness = RouterHarness(savedThreadRepository = repository)

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.DeleteSavedThread,
                    parameters = mapOf("thread" to "999")
                ),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Failed>(outcome)
            assertEquals(2, repository.getAllThreads().size)
        }
    }

    @Test
    fun confirmedClearSavedThreadsClearsManualRepository() {
        runBlocking {
            val repository = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = "manual")
            repository.addThreadToIndex(savedThread(threadId = "123", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            repository.addThreadToIndex(savedThread(threadId = "456", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
            val harness = RouterHarness(savedThreadRepository = repository)

            val outcome = confirmAndExecuteFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.ClearSavedThreads),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.Completed>(outcome)
            assertEquals(emptyList(), repository.getAllThreads())
        }
    }

    @Test
    fun threadScreenCommandWithExplicitTargetOpensThatThreadInsteadOfTheShownOne() {
        runBlocking {
            val harness = RouterHarness(
                navigationState = FutachaNavigationState(
                    selectedBoardId = "b",
                    selectedThreadId = "999"
                )
            )

            val readAloud = executeFutachaAiCommand(
                command = FutachaAiCommand(
                    action = FutachaAiAction.StartThreadReadAloud,
                    parameters = mapOf(
                        "boardId" to "b",
                        "boardUrl" to "https://may.2chan.net/b/",
                        "threadId" to "123"
                    ),
                    source = "watchos"
                ),
                inputs = harness.inputs()
            )
            val untargeted = executeFutachaAiCommand(
                command = FutachaAiCommand(FutachaAiAction.PauseThreadReadAloud),
                inputs = harness.inputs()
            )

            assertIs<FutachaAiCommandOutcome.NeedsForeground>(readAloud)
            assertIs<FutachaAiCommandOutcome.NeedsForeground>(untargeted)
            assertEquals("b", harness.navigationState.selectedBoardId)
            assertEquals("123", harness.navigationState.selectedThreadId)
        }
    }

    @Test
    fun lockRejectsEvenConfirmedDestructiveAndWatchCommands() = runBlocking {
        val harness = RouterHarness()
        val locked = harness.inputs().copy(isAppUnlocked = false)
        for (action in listOf(FutachaAiAction.ClearHistory, FutachaAiAction.OpenGallery,
            FutachaAiAction.StartThreadReadAloud, FutachaAiAction.DeleteBoard)) {
            val command = FutachaAiCommand(action, source = "watchos")
            assertIs<FutachaAiCommandOutcome.Failed>(executeFutachaAiCommand(
                command, locked, confirmedBy = com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest(command, "", "")
            ))
        }
        assertEquals(FutachaNavigationState(), harness.navigationState)
    }

    @Test
    fun lockHolderIsReadAtExecutionTime() = runBlocking<Unit> {
        val harness = RouterHarness()
        val lock = FutachaAppLockHolder().apply {
            unlockSession()
            setContentVisible(true)
        }
        val inputs = harness.inputs().copy(appLock = lock)
        // ON_STOP after the inputs were captured from composition (C-1).
        lock.lockSession()
        assertIs<FutachaAiCommandOutcome.Failed>(
            executeFutachaAiCommand(FutachaAiCommand(FutachaAiAction.OpenBoardList), inputs)
        )
        lock.unlockSession()
        assertIs<FutachaAiCommandOutcome.Completed>(
            executeFutachaAiCommand(FutachaAiCommand(FutachaAiAction.OpenBoardList), inputs)
        )
    }

    @Test
    fun openThreadUrlRejectsHostsOutsideFutabaAndRegisteredBoards() = runBlocking<Unit> {
        for (url in listOf(
            "https://evil.example/b/res/123.htm",
            "https://may.2chan.net.evil.example/b/res/123.htm",
            "https://may.2chan.net@evil.example/b/res/123.htm",
            "javascript://may.2chan.net/b/res/123.htm"
        )) {
            val harness = RouterHarness()
            val outcome = executeFutachaAiCommand(
                FutachaAiCommand(FutachaAiAction.OpenThreadFromUrl, mapOf("url" to url), source = "platform"),
                harness.inputs()
            )
            assertIs<FutachaAiCommandOutcome.Failed>(outcome, url)
            assertEquals(FutachaNavigationState(), harness.navigationState, url)
        }
        // A targeted thread action with a foreign URL is refused as well.
        val draftHarness = RouterHarness()
        assertIs<FutachaAiCommandOutcome.Failed>(
            executeFutachaAiCommand(
                FutachaAiCommand(
                    FutachaAiAction.StartThreadReadAloud,
                    mapOf("url" to "https://evil.example/b/res/123.htm")
                ),
                draftHarness.inputs()
            )
        )
    }

    // Z1b: the router's host check refuses what the compatibility canonicalizer refuses.
    @Test
    fun threadUrlHostCheckRefusesEscapesControlCharsAndOtherPorts() {
        for (url in listOf(
            "https://evil.com%40may.2chan.net/b/res/1.htm",
            "https://evil.com%5C%40may.2chan.net/b/res/1.htm",
            "https://evil.com\u0001.2chan.net/b/res/1.htm",
            "https://may.2chan.net:8080/b/res/1.htm",
            "https://may.2chan.net:/b/res/1.htm",
            "https://may.2chan.net:99999/b/res/1.htm",
            "https://may.2chan.net:44x/b/res/1.htm"
        )) {
            assertFalse(isAiThreadUrlAllowed(url, emptyList()), url)
        }
        assertTrue(isAiThreadUrlAllowed("https://may.2chan.net:443/b/res/1.htm", emptyList()))
        assertTrue(isAiThreadUrlAllowed("http://may.2chan.net:80/b/res/1.htm", emptyList()))
        assertTrue(isAiThreadUrlAllowed("https://MAY.2chan.net./b/res/1.htm", emptyList()))
        // A registered board's port must match; its default port is the same host.
        val withPort = listOf(board(id = "x", url = "http://board.example:8080/x/"))
        assertTrue(isAiThreadUrlAllowed("http://board.example:8080/x/res/1.htm", withPort))
        assertFalse(isAiThreadUrlAllowed("http://board.example:8081/x/res/1.htm", withPort))
        assertFalse(isAiThreadUrlAllowed("http://board.example/x/res/1.htm", withPort))
        val plain = listOf(board(id = "y", url = "https://board.example/y/"))
        assertTrue(isAiThreadUrlAllowed("http://board.example/y/res/1.htm", plain))
        assertFalse(isAiThreadUrlAllowed("https://board.example:8443/y/res/1.htm", plain))
    }

    @Test
    fun openThreadUrlAcceptsOtherFutabaHostsAndRegisteredBoardHosts() = runBlocking<Unit> {
        // A thread of img's 二次元裏 is not filed under may's (another board) when img's is not in the list.
        val notListed = RouterHarness()
        assertEquals(
            FutachaAiCommandOutcome.Failed(AI_THREAD_BOARD_NOT_REGISTERED_MESSAGE),
            executeFutachaAiCommand(
                FutachaAiCommand(FutachaAiAction.OpenThreadFromUrl, mapOf("url" to "https://IMG.2chan.net/b/res/123.htm"), source = "platform"),
                notListed.inputs()
            )
        )
        val futaba = RouterHarness(boards = listOf(board(), board(id = "img-b", url = "https://img.2chan.net/b/")))
        assertIs<FutachaAiCommandOutcome.Completed>(
            executeFutachaAiCommand(
                FutachaAiCommand(
                    FutachaAiAction.OpenThreadFromUrl,
                    mapOf("url" to "https://IMG.2chan.net/b/res/123.htm"),
                    source = "platform"
                ),
                futaba.inputs()
            )
        )
        assertEquals("https://IMG.2chan.net/b/res/123.htm", futaba.navigationState.selectedThreadUrl)
        assertEquals("img-b", futaba.navigationState.selectedBoardId)

        val custom = RouterHarness(boards = listOf(board(id = "x", url = "https://board.example/x/")))
        assertIs<FutachaAiCommandOutcome.Completed>(
            executeFutachaAiCommand(
                FutachaAiCommand(
                    FutachaAiAction.OpenThreadFromUrl,
                    mapOf("url" to "https://board.example/x/res/9.htm", "boardId" to "x")
                ),
                custom.inputs()
            )
        )
        assertEquals("9", custom.navigationState.selectedThreadId)
    }

    @Test
    fun linkSettingChangesNeedConfirmationButAssistantOnesDoNot() = runBlocking<Unit> {
        val harness = RouterHarness()
        val fromLink = FutachaAiCommand(FutachaAiAction.DisablePrivacyFilter, source = "platform")
        harness.stateStore.setPrivacyFilterEnabled(true)

        val pending = executeFutachaAiCommand(fromLink, harness.inputs())
        assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(pending)
        assertTrue(harness.stateStore.isPrivacyFilterEnabled.first())

        assertIs<FutachaAiCommandOutcome.Completed>(
            confirmAndExecuteFutachaAiCommand(fromLink, harness.inputs())
        )
        assertFalse(harness.stateStore.isPrivacyFilterEnabled.first())

        val ngFromLink = executeFutachaAiCommand(
            FutachaAiCommand(FutachaAiAction.AddNgWord, mapOf("word" to "x"), source = "ios"),
            harness.inputs()
        )
        assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(ngFromLink)
        assertTrue(harness.stateStore.ngWords.first().isEmpty())

        assertIs<FutachaAiCommandOutcome.Completed>(
            executeFutachaAiCommand(
                FutachaAiCommand(FutachaAiAction.EnablePrivacyFilter, source = "android-app-functions"),
                harness.inputs()
            )
        )
    }

    // ---- a delete takes the thread the confirmation showed, never the one on screen in its place ----

    @Test
    fun aHistoryDeleteByUrlDeletesThatThreadAndNotTheOneOnScreen() {
        runBlocking {
            val history = listOf(
                historyEntry(threadId = "11").copy(title = "old"),
                historyEntry(threadId = "22").copy(title = "wanted")
            )
            val harness = RouterHarness(
                history = history,
                navigationState = FutachaNavigationState(selectedBoardId = "b", selectedThreadId = "11")
            )
            harness.stateStore.setHistory(history)
            val command = FutachaAiCommand(
                FutachaAiAction.DeleteHistoryEntry,
                mapOf("threadUrl" to "https://may.2chan.net/b/res/22.htm")
            )

            val asked = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(executeFutachaAiCommand(command, harness.inputs()))
            assertTrue(asked.request.message.contains("「22」") && asked.request.message.contains("「wanted」"), asked.request.message)
            assertIs<FutachaAiCommandOutcome.Completed>(executeFutachaAiCommand(command, harness.inputs(), confirmedBy = asked.request))

            assertEquals(listOf("11"), harness.stateStore.history.first().map { it.threadId })
        }
    }

    @Test
    fun aSavedThreadDeleteByUrlOrTitleDeletesThatThreadAndNotTheOneOnScreen() {
        runBlocking {
            for (parameters in listOf(
                mapOf("threadUrl" to "https://may.2chan.net/b/res/22.htm"),
                mapOf("title" to "title-22"),
                mapOf("title" to "title-22", "thread" to "22", "board" to "二次元裏")
            )) {
                val repository = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = "manual")
                repository.addThreadToIndex(savedThread(threadId = "11", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
                repository.addThreadToIndex(savedThread(threadId = "22", boardId = "b"), startedAtMillis = Long.MAX_VALUE).getOrThrow()
                val harness = RouterHarness(
                    savedThreadRepository = repository,
                    navigationState = FutachaNavigationState(selectedBoardId = "b", selectedThreadId = "11")
                )
                val command = FutachaAiCommand(FutachaAiAction.DeleteSavedThread, parameters)

                val asked = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(executeFutachaAiCommand(command, harness.inputs()))
                assertTrue(asked.request.message.contains("「22」"), "$parameters: ${asked.request.message}")
                assertIs<FutachaAiCommandOutcome.Completed>(executeFutachaAiCommand(command, harness.inputs(), confirmedBy = asked.request))

                assertEquals(listOf("11"), repository.getAllThreads().map { it.threadId }, "$parameters: the thread on screen stays")
            }
        }
    }

    @Test
    fun aDeleteNamingAnUnknownBoardOrDisagreeingValuesIsRefusedBeforeTheQuestion() {
        runBlocking {
            val boards = listOf(board(id = "b"), board(id = "img", url = "https://may.2chan.net/img/"))
            val history = listOf(historyEntry(threadId = "11", boardId = "img", boardUrl = "https://may.2chan.net/img/"))
            val harness = RouterHarness(boards = boards, history = history)
            harness.stateStore.setHistory(history)
            for (parameters in listOf(
                mapOf("board" to "存在しない板", "thread" to "11"),
                mapOf("threadUrl" to "https://may.2chan.net/img/res/11.htm", "thread" to "12"),
                mapOf("threadUrl" to "https://may.2chan.net/img/res/11.htm", "board" to "b")
            )) {
                val outcome = executeFutachaAiCommand(FutachaAiCommand(FutachaAiAction.DeleteHistoryEntry, parameters), harness.inputs())
                assertIs<FutachaAiCommandOutcome.Failed>(outcome, "$parameters")
            }
            assertEquals(listOf("11"), harness.stateStore.history.first().map { it.threadId })
        }
    }

    @Test
    fun aConfirmedDeleteWhoseScreenMovedOnDeletesNothing() {
        runBlocking {
            val history = listOf(historyEntry(threadId = "11"), historyEntry(threadId = "22"))
            val harness = RouterHarness(
                history = history,
                navigationState = FutachaNavigationState(selectedBoardId = "b", selectedThreadId = "11")
            )
            harness.stateStore.setHistory(history)
            val command = FutachaAiCommand(FutachaAiAction.DeleteHistoryEntry)
            val asked = assertIs<FutachaAiCommandOutcome.NeedsConfirmation>(executeFutachaAiCommand(command, harness.inputs()))
            // The person opened 22 before saying OK to the question about 11.
            harness.navigationState = FutachaNavigationState(selectedBoardId = "b", selectedThreadId = "22")

            assertIs<FutachaAiCommandOutcome.Failed>(executeFutachaAiCommand(command, harness.inputs(), confirmedBy = asked.request))
            assertEquals(listOf("11", "22"), harness.stateStore.history.first().map { it.threadId })
        }
    }

    private class RouterHarness(
        val stateStore: AppStateStore = AppStateStore(FakePlatformStateStorage()),
        var navigationState: FutachaNavigationState = FutachaNavigationState(),
        val isAiCommandEnabled: Boolean = true,
        val savedThreadRepository: SavedThreadRepository? = null,
        val autoSavedThreadRepository: SavedThreadRepository? = null,
        val isCookieManagementAvailable: Boolean = true,
        val boards: List<BoardSummary> = listOf(
            BoardSummary(
                id = "b",
                name = "二次元裏",
                category = "futaba",
                url = "https://may.2chan.net/b/",
                description = "test board"
            )
        ),
        val history: List<ThreadHistoryEntry> = listOf(
            ThreadHistoryEntry(
                threadId = "123",
                boardId = "b",
                title = "テストスレ",
                titleImageUrl = "",
                boardName = "二次元裏",
                boardUrl = "https://may.2chan.net/b/",
                lastVisitedEpochMillis = 1L,
                replyCount = 10
            )
        )
    ) {
        fun inputs(): FutachaAiRouterInputs {
            return FutachaAiRouterInputs(
                stateStore = stateStore,
                boards = boards,
                history = history,
                navigationState = navigationState,
                updateNavigationState = { navigationState = it; FutachaAiMove.Made },
                historyRefresher = null,
                savedThreadRepository = savedThreadRepository,
                autoSavedThreadRepository = autoSavedThreadRepository,
                isCookieManagementAvailable = isCookieManagementAvailable,
                appVersion = "test",
                isAiCommandEnabled = isAiCommandEnabled
            )
        }
    }

    private fun board(
        id: String = "b",
        url: String = "https://may.2chan.net/b/"
    ): BoardSummary {
        return BoardSummary(
            id = id,
            name = if (id == "b") "二次元裏" else "二次元裏 $id",
            category = "futaba",
            url = url,
            description = "test board"
        )
    }

    private fun historyEntry(
        threadId: String = "123",
        boardId: String = "b",
        boardUrl: String = "https://may.2chan.net/b/"
    ): ThreadHistoryEntry {
        return ThreadHistoryEntry(
            threadId = threadId,
            boardId = boardId,
            title = "テストスレ",
            titleImageUrl = "",
            boardName = if (boardId == "b") "二次元裏" else "二次元裏 $boardId",
            boardUrl = boardUrl,
            lastVisitedEpochMillis = 1L,
            replyCount = 10
        )
    }

    private fun savedThread(threadId: String, boardId: String): SavedThread {
        return SavedThread(
            threadId = threadId,
            boardId = boardId,
            boardName = "board",
            title = "title-$threadId",
            storageId = buildThreadStorageId(boardId, threadId),
            thumbnailPath = null,
            savedAt = 1L,
            postCount = 1,
            imageCount = 0,
            videoCount = 0,
            totalSize = 1L,
            status = SaveStatus.COMPLETED
        )
    }
}

/**
 * The command as the person runs it: asked first, then run with the confirmation they said OK to (a delete goes on only
 * on the target that confirmation showed). A command that needs no confirmation runs at once.
 */
internal suspend fun confirmAndExecuteFutachaAiCommand(
    command: FutachaAiCommand,
    inputs: FutachaAiRouterInputs
): FutachaAiCommandOutcome {
    val asked = executeFutachaAiCommand(command, inputs)
    val request = (asked as? FutachaAiCommandOutcome.NeedsConfirmation)?.request ?: return asked
    return executeFutachaAiCommand(command, inputs, confirmedBy = request)
}
