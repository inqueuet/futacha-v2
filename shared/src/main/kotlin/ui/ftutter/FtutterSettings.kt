package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.classic.ftutter.FtutterKeys



internal fun Map<String, String>.ftutterInt(key: String, default: Int, range: IntRange): Int =
    this[key]?.trim()?.toIntOrNull()?.takeIf { it in range } ?: default

/** 統計の数を1つ増やす。壊れた値は0から数え直し、上限で止める（監査M2：保存されている値に足す）。 */
internal fun ftutterIncrementedCount(stored: String?): String {
    val current = stored?.trim()?.toIntOrNull()?.takeIf { it >= 0 } ?: 0
    return (if (current == Int.MAX_VALUE) current else current + 1).toString()
}

internal fun Map<String, String>.ftutterDouble(key: String, default: Double, range: ClosedFloatingPointRange<Double>): Double =
    this[key]?.trim()?.toDoubleOrNull()?.takeIf { !it.isNaN() && it in range } ?: default

internal fun Map<String, String>.ftutterBool(key: String, default: Boolean): Boolean =
    when (this[key]?.trim()?.lowercase()) {
        "true", "on", "1" -> true
        "false", "off", "0" -> false
        else -> default
    }

/** ARGB の保存値（10進または `#AARRGGBB`／`0x…`）。読めない値は null。 */
internal fun parseFtutterColor(raw: String?): Long? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val value = when {
        text.startsWith("#") -> text.drop(1).toLongOrNull(16)?.let { if (text.length == 7) it or 0xFF000000L else it }
        text.startsWith("0x", ignoreCase = true) -> text.drop(2).toLongOrNull(16)
        else -> text.toLongOrNull()
    } ?: return null
    return value and 0xFFFFFFFFL
}

/** デザインの設定。 */
internal data class FtutterDesignSettings(
    val mainColor: Long = FTUTTER_DEFAULT_MAIN_COLOR,
    val brightness: FtutterBrightness = FtutterBrightness.LIGHT,
    val catalogFontSize: Int = 15,
    val catalogNumberFontSize: Int = 14,
    val resuHeaderFontSize: Int = 13,
    val resuContentFontSize: Int = 15,
    val privacyCatalog: Double = 0.8,
    val privacyCatalogZoom: Double = 0.8,
    val privacyThread: Double = 0.8,
    val privacyThreadZoom: Double = 0.8,
    val privacyTabDrawer: Double = 0.8,
    val disableStretchAnimation: Boolean = true,
    val overrides: FtutterColorOverrides = FtutterColorOverrides()
)

private val FTUTTER_FONT_RANGE = 1..40

private val FTUTTER_OPACITY_RANGE = 0.0..1.0

internal fun parseFtutterDesign(preferences: Map<String, String>): FtutterDesignSettings {
    val p = preferences
    val defaults = FtutterColorOverrides()
    fun color(name: String) = parseFtutterColor(p[FtutterKeys.colorOverride(name)])
    val mainColor = parseFtutterColor(p[FtutterKeys.MAIN_COLOR])?.takeIf { it in FTUTTER_SEED_COLORS } ?: FTUTTER_DEFAULT_MAIN_COLOR
    return FtutterDesignSettings(
        mainColor = mainColor,
        brightness = FtutterBrightness.fromStored(p[FtutterKeys.THEME_MODE]?.trim()?.toIntOrNull()),
        catalogFontSize = p.ftutterInt(FtutterKeys.CATALOG_FONT_SIZE, 15, FTUTTER_FONT_RANGE),
        catalogNumberFontSize = p.ftutterInt(FtutterKeys.CATALOG_NUMBER_FONT_SIZE, 14, FTUTTER_FONT_RANGE),
        resuHeaderFontSize = p.ftutterInt(FtutterKeys.RESU_HEADER_FONT_SIZE, 13, FTUTTER_FONT_RANGE),
        resuContentFontSize = p.ftutterInt(FtutterKeys.RESU_CONTENT_FONT_SIZE, 15, FTUTTER_FONT_RANGE),
        privacyCatalog = p.ftutterDouble(FtutterKeys.PRIVACY_CATALOG, 0.8, FTUTTER_OPACITY_RANGE),
        privacyCatalogZoom = p.ftutterDouble(FtutterKeys.PRIVACY_CATALOG_ZOOM, 0.8, FTUTTER_OPACITY_RANGE),
        privacyThread = p.ftutterDouble(FtutterKeys.PRIVACY_THREAD, 0.8, FTUTTER_OPACITY_RANGE),
        privacyThreadZoom = p.ftutterDouble(FtutterKeys.PRIVACY_THREAD_ZOOM, 0.8, FTUTTER_OPACITY_RANGE),
        privacyTabDrawer = p.ftutterDouble(FtutterKeys.PRIVACY_TAB_DRAWER, 0.8, FTUTTER_OPACITY_RANGE),
        disableStretchAnimation = p.ftutterBool(FtutterKeys.DISABLE_STRETCH_ANIMATION, true),
        overrides = FtutterColorOverrides(
            background = color("background"), text = color("text"), toolBar = color("toolBar"),
            onToolBar = color("onToolBar"), onToolBarActive = color("onToolBarActive"), popUp = color("popUp"),
            highlight = color("highlight"), dividerCard = color("dividerCard"), onDividerCard = color("onDividerCard"),
            inTab = color("inTab"), gesture = color("gesture"), scrollBar = color("scrollBar"), indicator = color("indicator"), outline = color("outline"), kidoku = color("kidoku"), midoku = color("midoku"),
            onMidoku = color("onMidoku"), headerText = color("headerText"),
            resuSuu = color("resuSuu") ?: defaults.resuSuu, onResuSuu = color("onResuSuu") ?: defaults.onResuSuu,
            pickUp = color("pickUp") ?: defaults.pickUp, onPickUp = color("onPickUp") ?: defaults.onPickUp,
            kakikomi = color("kakikomi") ?: defaults.kakikomi, henshin = color("henshin") ?: defaults.henshin,
            quote = color("quote") ?: defaults.quote, link = color("link") ?: defaults.link, deleted = color("deleted") ?: defaults.deleted
        )
    )
}

/** 統計の4つの回数。 */
internal data class FtutterStats(val opened: Int = 0, val created: Int = 0, val replied: Int = 0, val soudane: Int = 0)

internal fun parseFtutterStats(p: Map<String, String>) = FtutterStats(
    opened = p.ftutterInt(FtutterKeys.STATS_OPENED, 0, 0..Int.MAX_VALUE),
    created = p.ftutterInt(FtutterKeys.STATS_CREATED, 0, 0..Int.MAX_VALUE),
    replied = p.ftutterInt(FtutterKeys.STATS_REPLIED, 0, 0..Int.MAX_VALUE),
    soudane = p.ftutterInt(FtutterKeys.STATS_SOUDANE, 0, 0..Int.MAX_VALUE)
)
