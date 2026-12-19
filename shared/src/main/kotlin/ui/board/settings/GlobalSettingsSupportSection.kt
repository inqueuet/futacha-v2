package com.valoser.futacha.shared.ui.board.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.billing.SupportProduct
import com.valoser.futacha.shared.billing.SupportPurchaseResult
import com.valoser.futacha.shared.billing.rememberSupportPurchaseClient
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.board.SettingsSection


@Composable
internal fun GlobalSettingsSupportPurchaseSection(
    snackbarHostState: androidx.compose.material3.SnackbarHostState
) {
    val purchaseClient = rememberSupportPurchaseClient()
    val coroutineScope = rememberCoroutineScope()
    var products by remember { mutableStateOf<List<SupportProduct>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isPurchasing by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val storeName = "Google Play"

    fun loadProducts() {
        isLoading = true
        loadError = null
        coroutineScope.launch {
            try {
                val result = purchaseClient.loadProducts()
                products = result.getOrDefault(emptyList())
                loadError = result.exceptionOrNull()?.message
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(purchaseClient) {
        loadProducts()
    }

    SettingsSection(
        title = "開発を応援",
        icon = Icons.Rounded.Favorite,
        description = "任意の開発支援です。支援しても機能差はありません。"
    ) {
        ListItem(
            headlineContent = { Text("$storeName 決済で応援") },
            supportingContent = {
                Text(
                    text = "ふたちゃは基本機能をすべて無償のまま提供し、広告も載せない方針です。一部機能は将来見直しや廃止の可能性がありますが、支援によって機能が増えたり制限が外れたりすることはありません。開発と保守には費用がかかるため、続けて使いたいと感じた方だけ任意で応援してください。$storeName のアプリ内課金を使います。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        when {
            isLoading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            products.isEmpty() -> {
                Text(
                    text = loadError ?: "$storeName の商品を取得できません。支援アイテムが有効か確認してください。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = {
                        loadProducts()
                    },
                    enabled = !isPurchasing
                ) {
                    Text("再読み込み")
                }
            }
            else -> products.forEach { product ->
                SupportProductButton(
                    product = product,
                    enabled = !isPurchasing,
                    onClick = {
                        coroutineScope.launch {
                            isPurchasing = true
                            val message = try {
                                val purchaseResult = purchaseClient.purchase(product)
                                when (purchaseResult) {
                                    SupportPurchaseResult.Success -> "応援ありがとうございます"
                                    SupportPurchaseResult.Canceled -> "購入をキャンセルしました"
                                    is SupportPurchaseResult.Unavailable -> purchaseResult.message
                                    is SupportPurchaseResult.Failed -> "購入に失敗しました: ${purchaseResult.message}"
                                    is SupportPurchaseResult.Unconfirmed -> purchaseResult.message
                                }
                            } finally {
                                // Also when the purchase call is cancelled or throws: the buttons must not stay disabled.
                                isPurchasing = false
                            }
                            snackbarHostState.showSnackbar(message)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun SupportProductButton(
    product: SupportProduct,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(
            imageVector = Icons.Rounded.Favorite,
            contentDescription = null,
            modifier = Modifier.padding(end = 8.dp)
        )
        Text("${product.title} ${product.formattedPrice}")
    }
    Text(
        text = product.description,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
