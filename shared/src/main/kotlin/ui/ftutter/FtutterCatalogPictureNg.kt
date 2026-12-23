package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.buildCompatCatalogRuleIndex
import com.valoser.futacha.shared.classic.classicCatalogRulesForBoard
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.ui.futaber.CatalogPictureNgSource
import com.valoser.futacha.shared.ui.futaber.futaberCatalogImageUrl

/** 「非表示・NG」の画面に出す、画像NGで消えたスレの理由。 */
internal const val FTUTTER_PICTURE_NG_REASON = "画像NG"

/**
 * カタログの画像NG（拡張「画像の長押しメニュー」がONの間だけ。原作には無い、利用者の依頼）。ルールは他のモードのカタログと
 * 共有で、似た画像（[source]）と同じ画像（[exact]）の両方が効く。[onRegister]は長押しの「画像NGに登録」。
 */
internal class FtutterCatalogPictureNg(
    val source: CatalogPictureNgSource,
    exactRules: List<ClassicNgRule>,
    private val scopeKey: String?,
    val onRegister: (CatalogItem) -> Unit,
) {
    private val exact = if (exactRules.isEmpty()) null else buildCompatCatalogRuleIndex(exactRules)
    val hidesSomething: Boolean get() = exact != null || source.phashRules.isNotEmpty()

    /** 公式の板でないと共有のルールを置く所が無く、画像の無いスレには登録する物が無い。 */
    fun canRegister(item: CatalogItem): Boolean = scopeKey != null && futaberCatalogImageUrl(item) != null

    fun hides(item: CatalogItem, similar: Set<String>): Boolean = item.id in similar || exact?.hides(item) == true

    companion object {
        /** [scopeKey]（共有の板のキー。公式の板でなければ null）の板に効くルールを、全モードの[rules]から選ぶ。 */
        fun of(boardUrl: String, scopeKey: String?, rules: List<ClassicNgRule>, threshold: Int?, client: FutachaHttp?, store: ClassicStore?,
            onRegister: (CatalogItem) -> Unit): FtutterCatalogPictureNg {
            val ofBoard = classicCatalogRulesForBoard(rules, scopeKey.orEmpty())
            return FtutterCatalogPictureNg(
                CatalogPictureNgSource(boardUrl, ofBoard.filter { it.kind == ClassicNgKind.CATALOG_IMAGE_PHASH },
                    threshold ?: ClassicImagePhash.DEFAULT_THRESHOLD, client, store),
                ofBoard.filter { it.kind == ClassicNgKind.CATALOG_IMAGE }, scopeKey, onRegister
            )
        }
    }
}

/** 画像NGを、題名のNGとピックアップの後の一覧に当てる。消えたスレは「非表示・NG」の画面に出る。 */
internal fun ftutterApplyPictureNg(result: FtutterCatalogNgResult, pictureNg: FtutterCatalogPictureNg?, similar: Set<String>): FtutterCatalogNgResult {
    if (pictureNg == null || (similar.isEmpty() && !pictureNg.hidesSomething)) return result
    val (removed, kept) = result.items.partition { pictureNg.hides(it, similar) }
    if (removed.isEmpty()) return result
    return result.copy(items = kept, ngRemoved = result.ngRemoved + removed, pictureRemoved = removed.mapTo(HashSet()) { it.threadUrl })
}
