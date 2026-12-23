package com.valoser.futacha

import android.app.appfunctions.AppFunctionException
import android.app.appfunctions.AppFunctionService
import android.app.appfunctions.ExecuteAppFunctionRequest
import android.app.appfunctions.ExecuteAppFunctionResponse
import android.app.appsearch.GenericDocument
import android.content.Intent
import android.content.pm.SigningInfo
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import com.valoser.futacha.shared.ai.FUTACHA_AI_COMMAND_ID_MAX_BYTES
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandBridge
import com.valoser.futacha.shared.ai.FutachaAiCommandId
import com.valoser.futacha.shared.ai.FutachaAiCommandReception
import com.valoser.futacha.shared.ai.describeFutachaAiCommandReception
import com.valoser.futacha.shared.ai.acceptFutachaAiCommandParameters
import com.valoser.futacha.shared.ai.FutachaAiParameters
import com.valoser.futacha.shared.ai.withoutFutachaAiCommandIds
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.ui.ExternalAiCommandRefusal
import com.valoser.futacha.shared.ui.externalAiCommandRefusal
import com.valoser.futacha.shared.ui.ExternalAiArrival
import com.valoser.futacha.shared.ui.ExternalAiQueueing
import com.valoser.futacha.shared.ui.externalAiCommandsOn
import com.valoser.futacha.shared.ui.externalAiLockSet
import com.valoser.futacha.shared.ui.queueExternalAiCommand
import com.valoser.futacha.shared.util.Logger
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@RequiresApi(36)
// Hilt hands in the profile store and the application scope (10-11); the started-MainActivity
// count stays on FutachaApplication (its activity callbacks own it).
@dagger.hilt.android.AndroidEntryPoint
class FutachaAppFunctionService : AppFunctionService() {
    @javax.inject.Inject
    internal lateinit var experienceProfileStoreProvider: dagger.Lazy<com.valoser.futacha.compat.AndroidExperienceProfileStore>
    @javax.inject.Inject @com.valoser.futacha.di.ApplicationScope
    internal lateinit var applicationScopeProvider: dagger.Lazy<kotlinx.coroutines.CoroutineScope>

    override fun onExecuteFunction(
        request: ExecuteAppFunctionRequest,
        callingPackage: String,
        callingPackageSigningInfo: SigningInfo,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException>
    ) {
        // How the lock looked as the command arrived, before any wait: a command that came while locked is refused even
        // when the app is unlocked meanwhile (the database opening, the activity starting).
        execute(request, callingPackage, cancellationSignal, callback, ExternalAiArrival.now())
    }

    private fun execute(
        request: ExecuteAppFunctionRequest,
        callingPackage: String,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException>,
        arrival: ExternalAiArrival,
    ) {
        if (cancellationSignal.isCanceled) {
            callback.onError(
                AppFunctionException(
                    AppFunctionException.ERROR_CANCELLED,
                    "Futacha AI command was cancelled"
                )
            )
            return
        }

        val requestedAction = request.functionIdentifier.takeIf { it.isNotBlank() }
            ?: return callback.onError(
                AppFunctionException(
                    AppFunctionException.ERROR_INVALID_ARGUMENT,
                    "Missing Futacha AI action identifier"
                )
            )
        val reception = describeFutachaAiCommandReception(requestedAction)
            ?: return callback.onError(
                AppFunctionException(
                    AppFunctionException.ERROR_INVALID_ARGUMENT,
                    "Unsupported Futacha AI action: $requestedAction"
                )
            )
        val action = FutachaAiAction.fromId(reception.actionId)
            ?: return callback.onError(
                AppFunctionException(
                    AppFunctionException.ERROR_INVALID_ARGUMENT,
                    "Unsupported Futacha AI action: $requestedAction"
                )
            )
        val profileStore = experienceProfileStoreProvider.get()
        if (profileStore.readActiveProfile() != ExperienceProfile.FUTACHA) {
            callback.onResult(
                ExecuteAppFunctionResponse(
                    buildResultDocument(
                        reception = reception,
                        commandId = "inactive-profile",
                        status = APP_FUNCTION_INACTIVE_PROFILE_STATUS,
                        message = "ふたちゃモードが選択されていないため操作しませんでした。",
                        duplicate = false
                    )
                )
            )
            return
        }
        // Every parameter is read whole and kept whole, or the request is refused (more than one value, too many, too
        // long, NUL): nothing is cut or dropped without a word. A value was cut to 12,001 characters before the check,
        // so a long text ending in an emoji lost the emoji and passed, and a value after 12,001 spaces became empty (an
        // id read as none, and a new one made).
        val sanitizedParameters = when (val read = request.parameters.toStringParameters()) {
            is AppFunctionParameters.Refused -> {
                callback.onError(AppFunctionException(AppFunctionException.ERROR_INVALID_ARGUMENT, read.reason))
                return
            }
            is AppFunctionParameters.Read -> when (val accepted = acceptFutachaAiCommandParameters(read.parameters)) {
                is FutachaAiParameters.Refused -> {
                    callback.onError(AppFunctionException(AppFunctionException.ERROR_INVALID_ARGUMENT, accepted.reason))
                    return
                }
                is FutachaAiParameters.Accepted -> accepted.parameters
            }
        }
        // The command's own reading of its id (FutachaAiCommand.id), as the app's: an id it cannot use is refused
        // here, not replaced by a new random one (a retry with it then ran twice).
        val commandId = when (val id = FutachaAiCommand(action, sanitizedParameters).id()) {
            FutachaAiCommandId.None -> UUID.randomUUID().toString()
            is FutachaAiCommandId.Id -> id.value
            FutachaAiCommandId.Unusable -> {
                callback.onError(
                    AppFunctionException(
                        AppFunctionException.ERROR_INVALID_ARGUMENT,
                        "commandId must be one value of at most $FUTACHA_AI_COMMAND_ID_MAX_BYTES bytes"
                    )
                )
                return
            }
        }
        val command = FutachaAiCommand(
            action = action,
            parameters = sanitizedParameters.withoutFutachaAiCommandIds() + ("commandId" to commandId),
            source = "android-app-functions"
        )
        // From here on the work is one job: a cancel from the caller stops it, and the caller is answered once however it
        // ends (an answer, a failure, a cancel, also one before the job started).
        answeringOnce(callback, cancellationSignal) { answer ->
            // 12-S1 (design part 2, 1-4): nothing is queued while the compatibility database is stopped or still
            // opening. An open database goes straight on; otherwise this waits and answers "unavailable". The wait is
            // part of the job: a cancel from the caller stops it (it was a launch of its own that no cancel reached).
            if (com.valoser.futacha.shared.state.room.compat.CompatDatabases.status(applicationContext).value !is
                    com.valoser.futacha.shared.state.room.compat.CompatDatabases.Status.Open &&
                !BackgroundDatabaseGate.isOpen(applicationContext)
            ) {
                answer.onResult(
                    ExecuteAppFunctionResponse(
                        buildResultDocument(
                            reception = reception,
                            commandId = "database-unavailable",
                            status = APP_FUNCTION_DATABASE_UNAVAILABLE_STATUS,
                            message = "アプリのデータを開けないため操作しませんでした。アプリを開いて確かめてください。",
                            duplicate = false
                        )
                    )
                )
                return@answeringOnce
            }
            var begunKey: String? = null
            try {
                // Refused while the app is locked or AI commands are off: nothing is queued to run after the next
                // unlock, and the caller is told instead of "accepted".
                val store = (application as? FutachaApplication)?.appStateStore
                val refusal = if (store == null) ExternalAiCommandRefusal.Locked else externalAiCommandRefusal(store, command, arrival)
                if (refusal != null) {
                    answer.onResult(ExecuteAppFunctionResponse(refusedDocument(reception, commandId, refusal)))
                    return@answeringOnce
                }
                // Audit 78: ids are per caller and per action. Two clients counting from 1 do not answer each other's
                // requests with "already accepted", and one client's id reused for another action is a new request.
                val idKey = appFunctionCommandIdKey(callingPackage, action.id, commandId)
                when (commandIds.begin(idKey)) {
                    AppFunctionCommandIdState.Pending -> {
                        // The first request with this id still waits for the app; it may yet fail (audit 77).
                        answer.onError(
                            AppFunctionException(
                                AppFunctionException.ERROR_CANCELLED,
                                "A Futacha AI command with the same commandId is in progress. Try again shortly."
                            )
                        )
                        return@answeringOnce
                    }
                    AppFunctionCommandIdState.Accepted -> {
                        answer.onResult(
                            ExecuteAppFunctionResponse(
                                buildResultDocument(
                                    reception = reception,
                                    commandId = commandId,
                                    status = APP_FUNCTION_DUPLICATE_STATUS,
                                    message = "同じ commandId の Futacha AI 操作は既に受け付け済みです。",
                                    duplicate = true
                                )
                            )
                        )
                        return@answeringOnce
                    }
                    AppFunctionCommandIdState.New -> begunKey = idKey
                }
                queueWhenShown(command, idKey, reception, commandId, answer, arrival)
                begunKey = null
            } catch (@Suppress("TooGenericExceptionCaught") ended: Throwable) { // every ending, rethrown after the give-back
                // Any ending before the id was settled gives it back: a failure left it pending for good, and every
                // retry with it was refused as "in progress".
                begunKey?.let(commandIds::forget)
                throw ended
            }
        }
    }

    /**
     * Runs [work] as the request's one job on the application's scope. A cancel from the caller stops it, and however it
     * ends the caller is answered exactly once: what [work] answered, or for a failure ERROR_APP_UNKNOWN_ERROR (it was
     * not answered, and the caller waited until its own time ran out), or for a cancel ERROR_CANCELLED, also when the job
     * was cancelled before it started (its body, and any `finally` in it, never ran).
     */
    private fun answeringOnce(
        callback: OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException>,
        cancellationSignal: CancellationSignal,
        work: suspend kotlinx.coroutines.CoroutineScope.(AnswerOnce) -> Unit,
    ) {
        val answer = AnswerOnce(callback)
        val job = launchAnsweredOnce(
            applicationScopeProvider.get(),
            answerFailure = { failure ->
                com.valoser.futacha.shared.util.Logger.e(TAG, "A Futacha AI command failed", failure)
                answer.onError(AppFunctionException(AppFunctionException.ERROR_APP_UNKNOWN_ERROR, "Futacha AI command failed"))
            },
            answerEnd = { answer.onError(AppFunctionException(AppFunctionException.ERROR_CANCELLED, "Futacha AI command was cancelled")) },
        ) { work(answer) }
        cancellationSignal.setOnCancelListener { job.cancel() }
    }

    /**
     * Queues [command] once the app is in front (the UI consumes the bridge at once). No MainActivity started: Android
     * 10+ silently blocks activity starts from a background service, and a command left in the bridge would then run
     * whenever the user opens the app later, so it is queued only once the activity has come to the foreground;
     * otherwise the caller is told the app could not be opened.
     */
    private suspend fun queueWhenShown(
        command: FutachaAiCommand,
        idKey: String,
        reception: FutachaAiCommandReception,
        commandId: String,
        answer: AnswerOnce,
        arrival: ExternalAiArrival,
    ) {
        val app = application as? FutachaApplication
        if (app == null || app.startedMainActivities.value > 0) {
            if (!enqueueCommand(command, idKey, reception, commandId, answer, arrival)) return
            commandIds.accept(idKey)
            openMainActivity()
            answer.onResult(acceptedResponse(reception, commandId))
            return
        }
        if (!openMainActivity()) {
            commandIds.forget(idKey)
            answer.onError(appNotOpenedError())
            return
        }
        val opened = withTimeoutOrNull(APP_FUNCTION_ACTIVITY_START_TIMEOUT_MILLIS) {
            app.startedMainActivities.first { it > 0 }
        } != null
        if (!opened) {
            Logger.w(TAG, "MainActivity did not start for AppFunction command; not queuing it")
            commandIds.forget(idKey)
            answer.onError(appNotOpenedError())
            return
        }
        if (!enqueueCommand(command, idKey, reception, commandId, answer, arrival)) return
        commandIds.accept(idKey)
        answer.onResult(acceptedResponse(reception, commandId))
    }

    /** The caller's callback, answered once: a cancel racing the answer never gives a second one. */
    private class AnswerOnce(
        private val callback: OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException>,
    ) : OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException> {
        private val answered = java.util.concurrent.atomic.AtomicBoolean(false)

        override fun onResult(result: ExecuteAppFunctionResponse) {
            if (answered.compareAndSet(false, true)) callback.onResult(result)
        }

        override fun onError(error: AppFunctionException) {
            if (answered.compareAndSet(false, true)) callback.onError(error)
        }
    }

    private fun refusedDocument(reception: FutachaAiCommandReception, commandId: String, refusal: ExternalAiCommandRefusal) =
        when (refusal) {
            ExternalAiCommandRefusal.Locked -> buildResultDocument(
                reception = reception,
                commandId = commandId,
                status = APP_FUNCTION_LOCKED_STATUS,
                message = "アプリのロック中のため操作しませんでした。アプリを開いてロックを解除してください。",
                duplicate = false
            )
            ExternalAiCommandRefusal.AiCommandsOff -> buildResultDocument(
                reception = reception,
                commandId = commandId,
                status = APP_FUNCTION_AI_COMMANDS_OFF_STATUS,
                message = "AIアプリ操作は設定でOFFのため操作しませんでした。",
                duplicate = false
            )
        }

    /**
     * Queues [command], checked once more against [arrival] in the same step on the main thread: a lock set while the
     * activity started, or an unlock after a locked arrival, refuses it here. The caller is answered when it is not queued.
     */
    private suspend fun enqueueCommand(
        command: FutachaAiCommand,
        idKey: String,
        reception: FutachaAiCommandReception,
        commandId: String,
        answer: AnswerOnce,
        arrival: ExternalAiArrival,
    ): Boolean {
        val store = (application as? FutachaApplication)?.appStateStore
        val queued = queueExternalAiCommand(
            command = command,
            arrival = arrival,
            readLockSet = { store?.let { externalAiLockSet(it) } ?: true },
            readAiCommandsOn = { store?.let { externalAiCommandsOn(it) } ?: false },
            lockThread = kotlinx.coroutines.Dispatchers.Main.immediate,
            enqueue = FutachaAiCommandBridge::enqueue,
        )
        when (queued) {
            ExternalAiQueueing.Queued -> return true
            is ExternalAiQueueing.Refused -> {
                commandIds.forget(idKey)
                answer.onResult(ExecuteAppFunctionResponse(refusedDocument(reception, commandId, queued.reason)))
            }
            ExternalAiQueueing.Busy -> {
                commandIds.forget(idKey)
                answer.onError(
                    AppFunctionException(
                        AppFunctionException.ERROR_CANCELLED,
                        "Futacha is busy. Open the app and try again."
                    )
                )
            }
        }
        return false
    }

    /** Returns false only when the start request itself was rejected. */
    private fun openMainActivity(): Boolean {
        val intent = Intent(this, MainActivity::class.java)
            // CLEAR_TOP|SINGLE_TOP: the existing root receives it, never a second MainActivity above a picker (M79).
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return runCatching {
            startActivity(intent)
        }.onFailure { error ->
            Logger.w(TAG, "Failed to open MainActivity for AppFunction command: ${error.message}")
        }.isSuccess
    }

    private fun appNotOpenedError() = AppFunctionException(
        AppFunctionException.ERROR_APP_UNKNOWN_ERROR,
        "Futacha could not be brought to the foreground. Open the app and try again."
    )

    private fun acceptedResponse(reception: FutachaAiCommandReception, commandId: String) =
        ExecuteAppFunctionResponse(
            buildResultDocument(
                reception = reception,
                commandId = commandId,
                status = reception.status,
                message = reception.message,
                duplicate = false
            )
        )

    private fun buildResultDocument(
        reception: FutachaAiCommandReception,
        commandId: String,
        status: String,
        message: String,
        duplicate: Boolean
    ): GenericDocument {
        val result = GenericDocument.Builder<GenericDocument.Builder<*>>(
            "futacha",
            "ai-command-result",
            "FutachaAiCommandResult"
        )
            .setPropertyString("commandId", commandId)
            .setPropertyString("status", status)
            .setPropertyString("action", reception.actionId)
            .setPropertyString("label", reception.actionLabel)
            .setPropertyString("risk", reception.risk.name)
            .setPropertyString("message", message)
            .setPropertyBoolean("requiresConfirmation", reception.requiresConfirmation)
            .setPropertyBoolean("duplicate", duplicate)
            .build()
        return result
    }

    /** The property names that are command parameters (not the action itself). */
    private fun GenericDocument?.parameterNames(): List<String> =
        this?.propertyNames.orEmpty()
            .filterNot { it.equals("action", ignoreCase = true) || it.equals("command", ignoreCase = true) }

    private fun GenericDocument?.toStringParameters(): AppFunctionParameters {
        val document = this ?: return AppFunctionParameters.Read(emptyMap())
        return appFunctionParametersOf(document.parameterNames()) { key -> document.scalarValues(key) }
    }

    /** The property's values that are not blank, of whichever kind it holds. */
    private fun GenericDocument.scalarValues(key: String): List<String> {
        return runCatching {
            getPropertyStringArray(key)?.toList()
                ?: getPropertyLongArray(key)?.map(Long::toString)
                ?: getPropertyDoubleArray(key)?.map(Double::toString)
                ?: getPropertyBooleanArray(key)?.map(Boolean::toString)
                ?: emptyList()
        }.getOrDefault(emptyList()).filter { it.isNotBlank() }
    }

    private companion object {
        private const val TAG = "FutachaAppFunctionService"
        private const val APP_FUNCTION_ACCEPTED_COMMAND_ID_MAX_COUNT = 256
        private const val APP_FUNCTION_DUPLICATE_STATUS = "accepted_duplicate"
        private const val APP_FUNCTION_INACTIVE_PROFILE_STATUS = "inactive_profile"
        private const val APP_FUNCTION_LOCKED_STATUS = "locked"
        private const val APP_FUNCTION_AI_COMMANDS_OFF_STATUS = "ai_commands_off"
        private const val APP_FUNCTION_DATABASE_UNAVAILABLE_STATUS = "unavailable"
        private const val APP_FUNCTION_ACTIVITY_START_TIMEOUT_MILLIS = 5_000L
        private val commandIds = AppFunctionCommandIds(APP_FUNCTION_ACCEPTED_COMMAND_ID_MAX_COUNT)
    }
}
