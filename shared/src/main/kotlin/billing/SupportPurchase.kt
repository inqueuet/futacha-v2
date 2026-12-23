@file:MustUseReturnValues

package com.valoser.futacha.shared.billing


import androidx.compose.runtime.Composable
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.QueryPurchasesParams
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val GOOGLE_PLAY_SUPPORT_PRODUCT_ID = "com.valoser.futacha.support"
const val APP_STORE_SUPPORT_PRODUCT_ID = "com.valoser.futacha.support.ios"

data class SupportProduct(
    val id: String,
    val title: String,
    val description: String,
    val formattedPrice: String
)

sealed interface SupportPurchaseResult {
    data object Success : SupportPurchaseResult
    data object Canceled : SupportPurchaseResult
    data class Unavailable(val message: String) : SupportPurchaseResult
    data class Failed(val message: String) : SupportPurchaseResult
    /**
     * Play may have taken the payment, but it cannot be proven that this flow's purchase went through: a purchase without
     * this flow's tag, an item already consumed by something not proven to be this app, or no answer in time. Neither a
     * success nor a failure; the purchase, when there is one, is still consumed, and the screen asks again when it is
     * shown again.
     */
    data class Unconfirmed(val message: String) : SupportPurchaseResult
}



fun supportProductFallbackTitle(id: String): String {
    return when (id) {
        GOOGLE_PLAY_SUPPORT_PRODUCT_ID,
        APP_STORE_SUPPORT_PRODUCT_ID -> "開発を応援"
        else -> "開発を応援"
    }
}

fun supportProductFallbackDescription(id: String): String {
    return when (id) {
        GOOGLE_PLAY_SUPPORT_PRODUCT_ID,
        APP_STORE_SUPPORT_PRODUCT_ID -> "広告なしで続けるための任意支援です。"
        else -> "任意の支援です。機能解放はありません。"
    }
}

private const val TAG = "SupportPurchase"
private const val BILLING_CONNECT_TIMEOUT_MILLIS = 8_000L
private const val BILLING_QUERY_TIMEOUT_MILLIS = 8_000L
private val supportProductIds = listOf(GOOGLE_PLAY_SUPPORT_PRODUCT_ID)

/** Support screens with a live client. The resume recovery stays out while one is open (it consumes the same purchases). */
private val openScreenClients = java.util.concurrent.atomic.AtomicInteger(0)

internal fun supportScreenClientOpen(): Boolean = openScreenClients.get() > 0

class SupportPurchaseClient internal constructor(
    private val context: Context,
    private val recoveryRun: Boolean = false
) {
    private var pendingPurchase: PendingGooglePurchase? = null
    private var productDetailsById: Map<String, ProductDetails> = emptyMap()
    private val closed = AtomicBoolean(false)
    // Purchase tokens whose consume request is in flight. All access happens on
    // the main thread (Play callbacks and close()).
    // Maps each token to the purchase flow waiting for its result, if any.
    private val consumingTokens = mutableMapOf<String, String?>()
    private var unconsumedPurchasesRecovered = false
    // Completed (on the main thread) when the last owned-purchase query has started its consumes.
    private var recoveryQueryDone = kotlinx.coroutines.CompletableDeferred<Unit>()
    // Whether the last owned-purchase query came back OK (main thread).
    private var recoveryQuerySucceeded = false
    // Completed (main thread) when no consume is in flight after the query; a failed consume is remembered.
    private val consumesSettled = kotlinx.coroutines.CompletableDeferred<Unit>()
    private var consumeFailed = false
    // Set (main thread) once the owned-purchase query has started its consumes; a consume from the purchase
    // listener that ends earlier must not settle the recovery's wait.
    private var recoveryConsumesStarted = false

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val supportPurchases = purchases.orEmpty().filter { it.isSupportProduct() }
                val currentFlowToken = pendingPurchase?.flowToken
                val match = matchFlowPurchase(supportPurchases.map { it.accountIdentifiers?.obfuscatedAccountId }, currentFlowToken)
                val currentFlowPurchase = (match as? FlowPurchaseMatch.Ours)?.let { supportPurchases[it.index] }
                // Completed purchases are consumed even when they belong to an earlier
                // flow (e.g. a pending payment that was approved later); otherwise the
                // item stays owned, blocks every later purchase and is auto-refunded.
                supportPurchases
                    .filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
                    .forEach { purchase ->
                        consumePurchase(
                            purchase = purchase,
                            flowToken = currentFlowToken?.takeIf { purchase === currentFlowPurchase }
                        )
                    }
                when {
                    match is FlowPurchaseMatch.Untagged -> {
                        // Play left the tag out: it may be this flow's or an earlier one's (a pending payment approved
                        // now). Consumed above; not told as this flow's success.
                        resumePending(SupportPurchaseResult.Unconfirmed(SUPPORT_PURCHASE_UNCONFIRMED_MESSAGE))
                    }
                    currentFlowPurchase == null -> {
                        // Earlier pending payments may update while a new purchase is open.
                        // Consume those above, but keep waiting for this flow's own result.
                        if (supportPurchases.isEmpty()) {
                            resumePending(SupportPurchaseResult.Failed("購入情報を確認できませんでした"))
                        }
                    }
                    currentFlowPurchase.purchaseState == Purchase.PurchaseState.PENDING -> {
                        resumePending(SupportPurchaseResult.Unavailable(SUPPORT_PURCHASE_PENDING_MESSAGE))
                    }
                    currentFlowPurchase.purchaseState != Purchase.PurchaseState.PURCHASED -> {
                        resumePending(SupportPurchaseResult.Failed("購入情報を確認できませんでした"))
                    }
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                resumePending(SupportPurchaseResult.Canceled)
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                // An earlier purchase was never consumed. Consume it so the next
                // attempt can succeed.
                recoverUnconsumedPurchases(force = true)
                resumePending(SupportPurchaseResult.Failed(SUPPORT_PURCHASE_ALREADY_OWNED_MESSAGE))
            }
            else -> {
                resumePending(SupportPurchaseResult.Failed(billingErrorMessage(billingResult.responseCode, "購入処理に失敗しました")))
            }
        }
    }

    // Ends the connection once: at close, after the last consume reply, or at the deadline when a reply never comes.
    private val connectionCloser = BillingConnectionCloser(
        end = {
            runCatching { billingClient.endConnection() }
                .onFailure { error -> Logger.w(TAG, "Failed to end billing connection: ${error.message}") }
        },
        schedule = { delayMillis, action -> android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(action, delayMillis) }
    )

    private val billingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(purchasesUpdatedListener)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    suspend fun loadProducts(): Result<List<SupportProduct>> {
        return try {
            check(!closed.get()) { "購入機能は終了しています" }
            withContext(Dispatchers.Main.immediate) { ensureReady() }
            val params = QueryProductDetailsParams.newBuilder()
                .setProductList(
                    supportProductIds.map { productId ->
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(productId)
                            .setProductType(BillingClient.ProductType.INAPP)
                            .build()
                    }
                )
                .build()
            // billing-ktx's suspend query (Phase 14 stage 4, 11-S1); a late answer after the timeout is dropped by it.
            val response = withTimeout(BILLING_QUERY_TIMEOUT_MILLIS) {
                withContext(Dispatchers.Main.immediate) { billingClient.queryProductDetails(params) }
            }
            require(response.billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                billingErrorMessage(response.billingResult.responseCode, "商品を取得できませんでした")
            }
            val products = response.productDetailsList.orEmpty()
            val purchasableProducts = products.filter { it.oneTimePurchaseOfferDetails != null }
            productDetailsById = purchasableProducts.associateBy { it.productId }
            Result.success(
                purchasableProducts
                .sortedBy { supportProductIds.indexOf(it.productId).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }
                .map { details ->
                    SupportProduct(
                        id = details.productId,
                        title = supportProductFallbackTitle(details.productId),
                        description = supportProductFallbackDescription(details.productId),
                        formattedPrice = details.oneTimePurchaseOfferDetails?.formattedPrice.orEmpty()
                    )
                }
            )
        } catch (timeout: TimeoutCancellationException) {
            // withTimeout expiry is a CancellationException too, but not a dismissed screen:
            // report it as a failed load so the UI leaves its loading state. A real cancellation
            // of the caller is re-thrown by ensureActive().
            currentCoroutineContext().ensureActive()
            Logger.w(TAG, "Google Play product query timed out: ${timeout.message.orEmpty()}")
            Result.failure(java.io.IOException("Google Play との通信がタイムアウトしました。しばらくしてからもう一度お試しください", timeout))
        } catch (cancellation: CancellationException) {
            // A dismissed settings screen must cancel the billing query instead
            // of turning cancellation into a normal failed Result.  Otherwise a
            // late Play callback can continue updating a disposed Compose tree.
            throw cancellation
        } catch (error: Exception) {
            Logger.w(TAG, "Google Play product query failed: ${error.message.orEmpty()}")
            Result.failure(error)
        }
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen suspend fun purchase(product: SupportProduct): SupportPurchaseResult {
        return try {
            // ProductDetails is short-lived.  Google recommends querying it again
            // before launching the flow because stale details can make
            // launchBillingFlow fail.  Do this before creating the pending
            // continuation so a catalog/query failure never leaves a purchase
            // suspended while the Play proxy activity is being launched.
            val refreshedProducts = loadProducts().getOrElse { error ->
                return SupportPurchaseResult.Failed(
                    error.message ?: "ストアの商品情報を取得できませんでした"
                )
            }
            val activity = context.findActivity()
                ?: return SupportPurchaseResult.Unavailable("購入画面を開けませんでした")
            if (closed.get() || activity.isFinishing || activity.isDestroyed) {
                return SupportPurchaseResult.Unavailable("購入画面を開けませんでした")
            }
            if (refreshedProducts.none { it.id == product.id }) {
                return SupportPurchaseResult.Unavailable("この商品は現在購入できません")
            }
            val details = productDetailsById[product.id]
                ?: return SupportPurchaseResult.Unavailable("ストアの商品情報を再読み込みしてください")
            if (details.oneTimePurchaseOfferDetails == null) {
                return SupportPurchaseResult.Unavailable("ストアの商品情報を再読み込みしてください")
            }
            withContext(Dispatchers.Main.immediate) {
                if (pendingPurchase != null) {
                    return@withContext SupportPurchaseResult.Unavailable("購入処理中です")
                }
                // Play's answer may never come (an answer naming only other purchases, a lost callback): the wait ends
                // as unconfirmed, and the owned purchases are read again, which consumes this one when it went through.
                waitForFlowResult(SUPPORT_PURCHASE_RESULT_WAIT_MILLIS, onNoAnswer = {
                    recoverUnconsumedPurchases(force = true)
                    SupportPurchaseResult.Unconfirmed(SUPPORT_PURCHASE_NO_ANSWER_MESSAGE)
                }) { suspendCancellableCoroutine<SupportPurchaseResult> { continuation ->
                    val flowToken = UUID.randomUUID().toString()
                    pendingPurchase = PendingGooglePurchase(continuation, flowToken)
                    continuation.invokeOnCancellation {
                        if (pendingPurchase?.continuation === continuation) pendingPurchase = null
                    }
                    val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details)
                        .build()
                    val billingFlowParams = BillingFlowParams.newBuilder()
                        .setProductDetailsParamsList(listOf(productDetailsParams))
                        .setObfuscatedAccountId(flowToken)
                        .build()
                    try {
                        if (closed.get() || activity.isFinishing || activity.isDestroyed) {
                            resumePending(SupportPurchaseResult.Unavailable("購入画面を開けませんでした"))
                            return@suspendCancellableCoroutine
                        }
                        val billingResult = billingClient.launchBillingFlow(activity, billingFlowParams)
                        if (billingResult.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
                            recoverUnconsumedPurchases(force = true)
                            resumePending(SupportPurchaseResult.Failed(SUPPORT_PURCHASE_ALREADY_OWNED_MESSAGE))
                        } else if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                            resumePending(SupportPurchaseResult.Failed(billingErrorMessage(billingResult.responseCode, "購入画面を開けませんでした")))
                        }
                    } catch (error: Exception) {
                        Logger.e(TAG, "Failed to launch Google Play billing flow", error)
                        resumePending(SupportPurchaseResult.Failed("購入画面を開けませんでした"))
                    }
                } }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.e(TAG, "Google Play billing purchase failed", error)
            SupportPurchaseResult.Failed(error.message ?: "購入処理に失敗しました")
        }
    }

    /**
     * Connects, consumes support purchases that completed while no screen waited (an approved pending
     * payment), and closes. For the app's resume; the consumes in flight end the connection when done.
     * True only when the owned purchases were read, so a failed run (offline, Play unavailable) can be retried.
     */
    suspend fun recoverAndClose(): Boolean {
        // The open support screen recovers on its own client; two clients consuming one token report
        // a false failure to the screen's purchase flow.
        if (supportScreenClientOpen()) { close(); return false }
        return try {
            withContext(Dispatchers.Main.immediate) {
                ensureReady()
                val queried = withTimeoutOrNull(BILLING_QUERY_TIMEOUT_MILLIS) { recoveryQueryDone.await() } != null &&
                    recoveryQuerySucceeded
                // A consume that failed (offline, Play error) leaves the purchase pending: not a finished run.
                queried &&
                    withTimeoutOrNull(BILLING_QUERY_TIMEOUT_MILLIS) { consumesSettled.await() } != null &&
                    !consumeFailed
            }
        } catch (timedOut: TimeoutCancellationException) {
            // The connect's own time limit (ensureReady): a run not finished, to be tried again, not a cancel of the caller.
            Logger.w(TAG, "Support purchase recovery timed out: ${timedOut.message.orEmpty()}")
            false
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w(TAG, "Support purchase recovery failed: ${error.message.orEmpty()}")
            false
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) { close() }
        }
    }

    /**
     * The screen showing this client came back to the front (main thread): the owned purchases are read again, so a
     * payment approved, or a flow's answer lost, while the person was away is consumed and given to the open flow.
     */
    fun recheckOnResume() {
        recoverUnconsumedPurchases(force = true)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        pendingPurchase?.continuation?.let {
            pendingPurchase = null
            if (it.isActive) {
                runCatching { it.resume(supportPurchaseAnswerOnClose()) }
                    .onFailure { error ->
                        Logger.w(TAG, "Purchase continuation was already completed during close: ${error.message}")
                    }
            }
        }
        // Ending the connection while a consume is in flight drops its callback and
        // leaves the purchase unconsumed. The last consume callback ends it instead, or the deadline does
        // when that reply never comes (audit 51).
        connectionCloser.closeAfterConsumes(inFlight = consumingTokens.isNotEmpty())
    }

    private fun endConnectionIfReady() {
        // Also while still connecting: a client closed mid-connect otherwise stayed bound to Play.
        connectionCloser.closeNow()
    }

    private suspend fun ensureReady() {
        if (billingClient.isReady) {
            recoverUnconsumedPurchases(force = false)
            return
        }
        val result = withTimeout(BILLING_CONNECT_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine<BillingResult> { continuation ->
                val completed = AtomicBoolean(false)
                continuation.invokeOnCancellation { completed.set(true) }
                try {
                    billingClient.startConnection(object : BillingClientStateListener {
                        override fun onBillingSetupFinished(billingResult: BillingResult) {
                            if (completed.compareAndSet(false, true) && continuation.isActive) {
                                continuation.resume(billingResult)
                            }
                        }

                        override fun onBillingServiceDisconnected() {
                            Logger.w(TAG, "Google Play Billing service disconnected")
                        }
                    })
                } catch (@Suppress("TooGenericExceptionCaught") refused: RuntimeException) {
                    // Refused at once: the connect fails as it did by the throw, said here so no call is left bare.
                    if (completed.compareAndSet(false, true) && continuation.isActive) continuation.resumeWithException(refused)
                }
            }
        }
        if (closed.get()) {
            // Closed while the connection was being made: end it now that it is set up (again: the end at close
            // may have come before the connection existed).
            connectionCloser.endAgain()
            throw CancellationException("SupportPurchaseClient closed")
        }
        require(result.responseCode == BillingClient.BillingResponseCode.OK) {
            billingErrorMessage(result.responseCode, "Google Play Billing に接続できませんでした")
        }
        recoverUnconsumedPurchases(force = false)
    }

    /**
     * Consumes support purchases that completed while no flow was waiting (approved
     * pending payments, a crash before consume, a closed screen). Runs once per
     * client unless [force]d. Must be called on the main thread.
     */
    private fun recoverUnconsumedPurchases(force: Boolean) {
        if (closed.get() || !billingClient.isReady) return
        if (unconsumedPurchasesRecovered && !force) return
        unconsumedPurchasesRecovered = true
        val done = kotlinx.coroutines.CompletableDeferred<Unit>().also { recoveryQueryDone = it }
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        runCatching {
            billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
                if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                    Logger.w(TAG, "Failed to query owned purchases: ${billingResult.responseCode}")
                    // Play calls back on its own thread; the flag is only touched on the main thread.
                    runOnMain { unconsumedPurchasesRecovered = false; done.complete(Unit) }
                    return@queryPurchasesAsync
                }
                val owned = purchases.filter {
                    it.isSupportProduct() && it.purchaseState == Purchase.PurchaseState.PURCHASED
                }
                runOnMain {
                    // A support screen that opened meanwhile consumes these itself. Skipping is not a finished
                    // run (audit 52): the resume recovery then tries again instead of waiting about an hour.
                    val consumeHere = supportRecoveryConsumesHere(recoveryRun, supportScreenClientOpen())
                    recoveryQuerySucceeded = consumeHere
                    if (consumeHere) {
                        // A purchase tagged with the open flow's token is that flow's: its consume answers the flow.
                        val open = pendingPurchase?.flowToken
                        owned.forEach { purchase ->
                            consumePurchase(purchase, flowToken = open?.takeIf { purchase.accountIdentifiers?.obfuscatedAccountId == it })
                        }
                    }
                    recoveryConsumesStarted = true
                    if (consumingTokens.isEmpty()) consumesSettled.complete(Unit)
                    done.complete(Unit)
                }
            }
        }.onFailure { error ->
            unconsumedPurchasesRecovered = false
            done.complete(Unit)
            Logger.w(TAG, "Failed to start owned purchase query: ${error.message}")
        }
    }

    private fun runOnMain(block: () -> Unit) {
        val mainLooper = android.os.Looper.getMainLooper()
        if (android.os.Looper.myLooper() == mainLooper) {
            block()
        } else {
            android.os.Handler(mainLooper).post(block)
        }
    }

    private fun consumePurchase(purchase: Purchase, flowToken: String?) {
        val token = purchase.purchaseToken
        if (consumingTokens.containsKey(token)) {
            // Already being consumed (e.g. by the owned-purchase recovery); let that
            // callback report to this flow too.
            if (flowToken != null) consumingTokens[token] = flowToken
            return
        }
        consumingTokens[token] = flowToken
        val params = ConsumeParams.newBuilder()
            .setPurchaseToken(token)
            .build()
        // A consume Play refuses at once (a client not ready throws) ends as a failed reply would: the token left in
        // flight kept the flow waiting, the recovery unsettled and the close waiting out its deadline.
        try {
            billingClient.consumeAsync(params) { billingResult, _ -> runOnMain { consumeEnded(token, flowToken, billingResult.responseCode) } }
        } catch (@Suppress("TooGenericExceptionCaught") refused: RuntimeException) {
            Logger.w(TAG, "Play refused the consume: ${refused::class.simpleName}")
            runOnMain { consumeEnded(token, flowToken, BillingClient.BillingResponseCode.ERROR) }
        }
    }

    /** The end of one consume (main thread): its reply, or Play refusing it at once. */
    private fun consumeEnded(token: String, flowToken: String?, responseCode: Int) {
        val waitingFlowToken = consumingTokens.remove(token) ?: flowToken
        if (closed.get() && consumingTokens.isEmpty()) {
            endConnectionIfReady()
        }
        val answer = supportConsumeAnswer(responseCode, consumedByThisApp = SupportConsumedTokens.contains(token))
        if (answer == SupportConsumeAnswer.Consumed) SupportConsumedTokens.add(token)
        if (answer is SupportConsumeAnswer.Failed) {
            Logger.w(TAG, "Failed to consume support purchase: $responseCode")
            consumeFailed = true
        }
        resumePendingForFlow(waitingFlowToken, supportFlowResultOf(answer))
        // After the result is noted: the recovery run reads consumeFailed once this completes.
        if (recoveryConsumesStarted && consumingTokens.isEmpty()) consumesSettled.complete(Unit)
    }

    private fun resumePendingForFlow(flowToken: String?, result: SupportPurchaseResult) {
        if (flowToken == null || pendingPurchase?.flowToken != flowToken) return
        resumePending(result)
    }

    private fun resumePending(result: SupportPurchaseResult) {
        val continuation = pendingPurchase?.continuation ?: return
        pendingPurchase = null
        if (!continuation.isActive) return
        runCatching { continuation.resume(result) }
            .onFailure { error -> Logger.w(TAG, "Purchase callback arrived after cancellation: ${error.message}") }
    }
}

/**
 * A Japanese message for a Play Billing response code. Play's debugMessage is English developer text,
 * so it is logged only and never shown.
 */
/** How long a closed client waits for the replies of its consumes before it ends the connection anyway. */
internal const val SUPPORT_CONSUME_CLOSE_DEADLINE_MILLIS = 30_000L

/**
 * Ends the billing connection exactly once (main thread). A close with consumes in flight waits for their replies,
 * but no longer than [SUPPORT_CONSUME_CLOSE_DEADLINE_MILLIS]: a reply that never came kept the client bound to Play.
 */
internal class BillingConnectionCloser(
    private val end: () -> Unit,
    private val schedule: (delayMillis: Long, action: () -> Unit) -> Unit,
) {
    private var ended = false

    fun closeNow() {
        if (ended) return
        ended = true
        end()
    }

    /** A connection set up after the close ended it (closed mid-connect) is ended again. */
    fun endAgain() {
        ended = true
        end()
    }

    fun closeAfterConsumes(inFlight: Boolean) {
        if (!inFlight) closeNow() else schedule(SUPPORT_CONSUME_CLOSE_DEADLINE_MILLIS) { closeNow() }
    }
}

/**
 * Whether this client consumes the owned purchases it just read. A resume recovery leaves them to a support screen
 * opened meanwhile, and that run then counts as not finished, so it is retried on the next resume.
 */
internal fun supportRecoveryConsumesHere(recoveryRun: Boolean, supportScreenOpen: Boolean): Boolean =
    !(recoveryRun && supportScreenOpen)

internal fun billingErrorMessage(responseCode: Int, fallback: String): String = when (responseCode) {
    BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE,
    BillingClient.BillingResponseCode.SERVICE_DISCONNECTED,
    BillingClient.BillingResponseCode.NETWORK_ERROR ->
        "Google Play に接続できませんでした。通信を確かめて、もう一度お試しください"
    BillingClient.BillingResponseCode.BILLING_UNAVAILABLE ->
        "この端末では Google Play の購入を使えません（Play ストアのアカウントを確かめてください）"
    BillingClient.BillingResponseCode.ITEM_UNAVAILABLE -> "この商品は現在購入できません"
    BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED -> "この端末の Google Play では購入できません"
    BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> SUPPORT_PURCHASE_ALREADY_OWNED_MESSAGE
    else -> "$fallback（コード $responseCode）"
}

/** What a consume's reply proves (CLAUDE.md, failure 15: the in-between answer is a type of its own). */
internal sealed interface SupportConsumeAnswer {
    /** Play consumed it now. */
    data object Consumed : SupportConsumeAnswer
    /** Play says it is not owned, and this app consumed this token before: done. */
    data object ConsumedBeforeByThisApp : SupportConsumeAnswer
    /** Play says it is not owned, and nothing proves this app consumed it (another device, a refund, a cancel). */
    data object NotOwned : SupportConsumeAnswer
    data class Failed(val responseCode: Int) : SupportConsumeAnswer
}

/**
 * The answer a consume's [responseCode] gives. ITEM_NOT_OWNED was taken as success for a waiting flow, on the guess
 * that the resume recovery had consumed it first; it is success only when [consumedByThisApp] proves it.
 */
internal fun supportConsumeAnswer(responseCode: Int, consumedByThisApp: Boolean): SupportConsumeAnswer = when (responseCode) {
    BillingClient.BillingResponseCode.OK -> SupportConsumeAnswer.Consumed
    BillingClient.BillingResponseCode.ITEM_NOT_OWNED ->
        if (consumedByThisApp) SupportConsumeAnswer.ConsumedBeforeByThisApp else SupportConsumeAnswer.NotOwned
    else -> SupportConsumeAnswer.Failed(responseCode)
}

/** What a waiting flow is told of its purchase's consume. */
internal fun supportFlowResultOf(answer: SupportConsumeAnswer): SupportPurchaseResult = when (answer) {
    SupportConsumeAnswer.Consumed, SupportConsumeAnswer.ConsumedBeforeByThisApp -> SupportPurchaseResult.Success
    SupportConsumeAnswer.NotOwned -> SupportPurchaseResult.Unconfirmed(SUPPORT_PURCHASE_NOT_OWNED_MESSAGE)
    is SupportConsumeAnswer.Failed -> SupportPurchaseResult.Failed(billingErrorMessage(answer.responseCode, "購入の確定に失敗しました"))
}

/** The purchase tokens this app consumed in this process (any client), newest last, at most [MAX]. */
internal object SupportConsumedTokens {
    private const val MAX = 64
    private val tokens = LinkedHashSet<String>()

    fun add(token: String) = synchronized(tokens) {
        tokens.remove(token)
        tokens.add(token)
        while (tokens.size > MAX) tokens.remove(tokens.first())
    }

    fun contains(token: String): Boolean = synchronized(tokens) { token in tokens }
}

private const val SUPPORT_PURCHASE_PENDING_MESSAGE =
    "購入は保留中です。支払いが完了すると自動的に確定されます"
internal const val SUPPORT_PURCHASE_UNCONFIRMED_MESSAGE =
    "購入を確認しています。支払いが済んでいれば自動的に確定されます"
internal const val SUPPORT_PURCHASE_NOT_OWNED_MESSAGE =
    "この購入が確定したか確認できませんでした。Google Play の購入履歴を確かめてください"
internal const val SUPPORT_PURCHASE_CLOSED_MESSAGE =
    "購入の結果を待たずに画面を閉じました。支払いが済んでいれば自動的に確定されます"

/**
 * What a purchase still open is answered when its client closes (the screen went away). Not "cancelled": the person
 * did not cancel, and Play may have taken the payment; the purchase is consumed when the app next reads its purchases.
 */
internal fun supportPurchaseAnswerOnClose(): SupportPurchaseResult = SupportPurchaseResult.Unconfirmed(SUPPORT_PURCHASE_CLOSED_MESSAGE)

internal const val SUPPORT_PURCHASE_NO_ANSWER_MESSAGE =
    "Google Play から結果が届きませんでした。支払いが済んでいれば自動的に確定されます"
private const val SUPPORT_PURCHASE_ALREADY_OWNED_MESSAGE =
    "前回の購入が未確定でした。確定処理を行ったので、少し待ってからもう一度お試しください"

/** Which of the purchases Play gave is the open flow's. */
internal sealed interface FlowPurchaseMatch {
    /** Tagged with the open flow's token: its own. */
    data class Ours(val index: Int) : FlowPurchaseMatch
    /** None tagged with it, but one carries no tag (Play may leave it out): it may be its own or an earlier flow's. */
    data class Untagged(val index: Int) : FlowPurchaseMatch
    data object None : FlowPurchaseMatch
}

/**
 * The open flow's purchase among purchases with these obfuscated account ids. Every flow of this app tags its purchase,
 * so one tagged with another token is an earlier flow's. An untagged one is neither proven ours nor another's: before,
 * one bought less than 10 minutes before the flow opened was taken as this flow's success.
 */
internal fun matchFlowPurchase(accountIds: List<String?>, flowToken: String?): FlowPurchaseMatch {
    if (flowToken == null) return FlowPurchaseMatch.None
    val tagged = accountIds.indexOf(flowToken)
    if (tagged >= 0) return FlowPurchaseMatch.Ours(tagged)
    val untagged = accountIds.indexOfFirst { it.isNullOrBlank() }
    return if (untagged >= 0) FlowPurchaseMatch.Untagged(untagged) else FlowPurchaseMatch.None
}

/** How long a flow waits for Play's answer before it says the result is unconfirmed and reads the purchases again. */
internal const val SUPPORT_PURCHASE_RESULT_WAIT_MILLIS = 10 * 60 * 1000L

/** [wait]'s answer, or [onNoAnswer]'s once [waitMillis] passed without one (the wait is cancelled then). */
internal suspend fun <T> waitForFlowResult(waitMillis: Long, onNoAnswer: () -> T, wait: suspend () -> T): T =
    withTimeoutOrNull(waitMillis) { wait() } ?: onNoAnswer()

private fun Purchase.isSupportProduct(): Boolean =
    products.any { it in supportProductIds }

private data class PendingGooglePurchase(
    val continuation: CancellableContinuation<SupportPurchaseResult>,
    val flowToken: String,
)

/** Builds a client for one recovery run (see [SupportPurchaseClient.recoverAndClose]). */
fun newSupportPurchaseRecoveryClient(context: Context): SupportPurchaseClient =
    SupportPurchaseClient(context, recoveryRun = true)

/** The shortest gap between recovery runs on resume. */
internal const val SUPPORT_PURCHASE_RECOVERY_INTERVAL_MILLIS = 60 * 60 * 1000L

/**
 * At most once an hour: whether a recovery run is due, given the last run's wall-clock time. Hourly, not daily:
 * a purchase approved just after a run must not wait for the next day (Play refunds it after 3 days), and the
 * owned-purchase query is answered from Play's local cache.
 */
fun isSupportPurchaseRecoveryDue(lastRunMillis: Long, nowMillis: Long): Boolean =
    lastRunMillis <= 0L || nowMillis < lastRunMillis || nowMillis - lastRunMillis >= SUPPORT_PURCHASE_RECOVERY_INTERVAL_MILLIS

@Composable
fun rememberSupportPurchaseClient(): SupportPurchaseClient {
    val context = LocalContext.current
    val client = remember(context) { SupportPurchaseClient(context) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(client) {
        openScreenClients.incrementAndGet()
        onDispose {
            openScreenClients.decrementAndGet()
            client.close()
        }
    }
    // The app's resume recovery leaves the purchases to this open screen, so this screen reads them again on each
    // resume (before, it read them once, and a payment approved while the person was away waited for another screen).
    DisposableEffect(client, lifecycle) {
        val recheck = SupportResumeRecheck(client::recheckOnResume)
        lifecycle.addObserver(recheck)
        onDispose { lifecycle.removeObserver(recheck) }
    }
    return client
}

private tailrec fun Context.findActivity(): Activity? {
    return when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}

/** Calls [recheck] each time the screen comes back to the front, the first time included. */
internal class SupportResumeRecheck(private val recheck: () -> Unit) : androidx.lifecycle.LifecycleEventObserver {
    override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: androidx.lifecycle.Lifecycle.Event) {
        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) recheck()
    }
}
