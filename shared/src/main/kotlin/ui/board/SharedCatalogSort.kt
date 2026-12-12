package com.valoser.futacha.shared.ui.board

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.ui.toshiaki.*

internal fun CatalogMode.sharedCatalogSort(): ClassicCatalogSort? = when (this) {
    CatalogMode.Catalog -> ClassicCatalogSort.CATALOG
    CatalogMode.New -> ClassicCatalogSort.NEW
    CatalogMode.Old -> ClassicCatalogSort.OLD
    CatalogMode.Many -> ClassicCatalogSort.MANY
    CatalogMode.Few -> ClassicCatalogSort.FEW
    CatalogMode.Momentum -> ClassicCatalogSort.LIVELY
    else -> null
}
