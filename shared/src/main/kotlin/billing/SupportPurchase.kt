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
                val currentFlowPurchase = supportPurchases.getOrNull(
                    selectCurrentFlowPurchaseIndex(
                        accountIds = supportPurchases.map { it.accountIdentifiers?.obfuscatedAccountId },
                        flowToken = currentFlowToken,
                        purchaseTimes = supportPurchases.map { it.purchaseTime },
                        flowStartedAtMillis = pendingPurchase?.startedAtMillis
                    )
                )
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

    suspend fun purchase(product: SupportProduct): SupportPurchaseResult {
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
                suspendCancellableCoroutine<SupportPurchaseResult> { continuation ->
                    val flowToken = UUID.randomUUID().toString()
                    pendingPurchase = PendingGooglePurchase(continuation, flowToken, System.currentTimeMillis())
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
                }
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
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w(TAG, "Support purchase recovery failed: ${error.message.orEmpty()}")
            false
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) { close() }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        pendingPurchase?.continuation?.let {
            pendingPurchase = null
            if (it.isActive) {
                runCatching { it.resume(SupportPurchaseResult.Canceled) }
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
                        owned.forEach { purchase -> consumePurchase(purchase, flowToken = null) }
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
        billingClient.consumeAsync(params) { billingResult, _ ->
            runOnMain {
                val waitingFlowToken = consumingTokens.remove(token) ?: flowToken
                if (closed.get() && consumingTokens.isEmpty()) {
                    endConnectionIfReady()
                }
                if (supportConsumeSucceeded(billingResult.responseCode, waitingFlowToken != null)) {
                    resumePendingForFlow(waitingFlowToken, SupportPurchaseResult.Success)
                } else {
                    Logger.w(TAG, "Failed to consume support purchase: ${billingResult.responseCode}")
                    consumeFailed = true
                    resumePendingForFlow(
                        waitingFlowToken,
                        SupportPurchaseResult.Failed(billingErrorMessage(billingResult.responseCode, "購入の確定に失敗しました"))
                    )
                }
                // After the result is noted: the recovery run reads consumeFailed once this completes.
                if (recoveryConsumesStarted && consumingTokens.isEmpty()) consumesSettled.complete(Unit)
            }
        }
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

/**
 * Whether a consume ended the purchase. ITEM_NOT_OWNED for a flow's own fresh purchase means another client
 * (the resume recovery) consumed it first: the payment went through, so the flow reports success.
 */
internal fun supportConsumeSucceeded(responseCode: Int, forWaitingFlow: Boolean): Boolean =
    responseCode == BillingClient.BillingResponseCode.OK ||
        (forWaitingFlow && responseCode == BillingClient.BillingResponseCode.ITEM_NOT_OWNED)

private const val SUPPORT_PURCHASE_PENDING_MESSAGE =
    "購入は保留中です。支払いが完了すると自動的に確定されます"
private const val SUPPORT_PURCHASE_ALREADY_OWNED_MESSAGE =
    "前回の購入が未確定でした。確定処理を行ったので、少し待ってからもう一度お試しください"

/**
 * Index of the open flow's purchase among purchases with these obfuscated account
 * ids: the one tagged with [flowToken], else one Play returned without account
 * identifiers (Play may omit them; waiting for a tag that never comes kept the
 * purchase screen waiting forever). Every flow of this app tags its purchase, so
 * one tagged with another token is an earlier flow's and is not taken.
 * -1 when none, or when no flow is open.
 */
internal fun selectCurrentFlowPurchaseIndex(
    accountIds: List<String?>,
    flowToken: String?,
    purchaseTimes: List<Long>? = null,
    flowStartedAtMillis: Long? = null,
): Int {
    if (flowToken == null) return -1
    val tagged = accountIds.indexOf(flowToken)
    if (tagged >= 0) return tagged
    // Audit 53: an untagged purchase made before this flow opened is an earlier one's (its result is not this
    // screen's to show). The slack allows for the device clock against Play's.
    return accountIds.indices.firstOrNull { index ->
        accountIds[index].isNullOrBlank() && (flowStartedAtMillis == null || purchaseTimes == null ||
            (purchaseTimes.getOrNull(index) ?: Long.MAX_VALUE) >= flowStartedAtMillis - SUPPORT_FLOW_CLOCK_SLACK_MILLIS)
    } ?: -1
}

/** How far Play's purchase time may lag the device clock and still count as this flow's purchase. */
internal const val SUPPORT_FLOW_CLOCK_SLACK_MILLIS = 10 * 60 * 1000L

private fun Purchase.isSupportProduct(): Boolean =
    products.any { it in supportProductIds }

private data class PendingGooglePurchase(
    val continuation: CancellableContinuation<SupportPurchaseResult>,
    val flowToken: String,
    val startedAtMillis: Long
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
    DisposableEffect(client) {
        openScreenClients.incrementAndGet()
        onDispose {
            openScreenClients.decrementAndGet()
            client.close()
        }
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
