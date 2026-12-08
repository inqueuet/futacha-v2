package com.valoser.futacha.shared.ui.ftutter

/**
 * T-B5：カタログを原作（Catalog）に合わせる決まり。
 *
 * - H5：セルの長押しは、画像の部分は押している間だけ拡大、題名の部分はメニュー。
 */
internal enum class FtutterCatalogPress { ZOOM, MENU }

/** 長押しした所で決まる動き（H5）。[imageBottom]は画像の下端（セルの中のy）。無ければ（題名の無いセル等）拡大。 */
internal fun ftutterCatalogPress(y: Float, imageBottom: Float?, useZoom: Boolean): FtutterCatalogPress = when {
    // 「長押しで拡大」をOFFにした時は、どこでもメニュー（原作の設定と同じ）。
    !useZoom -> FtutterCatalogPress.MENU
    imageBottom == null || y <= imageBottom -> FtutterCatalogPress.ZOOM
    else -> FtutterCatalogPress.MENU
}
