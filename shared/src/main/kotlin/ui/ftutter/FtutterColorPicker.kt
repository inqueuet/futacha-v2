package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import kotlin.math.roundToInt

/** 色相（0〜360）・彩度・明度（0〜1）。原作の色の面と色相の帯の位置。 */
internal data class FtutterHsv(val hue: Float, val saturation: Float, val value: Float, val alpha: Float = 1f) {
    fun toArgb(): Long = (Color.hsv(hue.coerceIn(0f, 360f) % 360f, saturation.coerceIn(0f, 1f), value.coerceIn(0f, 1f), alpha.coerceIn(0f, 1f))
        .toArgb().toLong() and 0xFFFFFFFFL)
}

/** ARGB の数から色相・彩度・明度へ（色の面の印の位置）。 */
internal fun ftutterHsvOf(argb: Long): FtutterHsv {
    val a = ((argb ushr 24) and 0xFF) / 255f
    val r = ((argb ushr 16) and 0xFF) / 255f
    val g = ((argb ushr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val d = max - min
    val hue = when {
        d == 0f -> 0f
        max == r -> 60f * (((g - b) / d) % 6f)
        max == g -> 60f * ((b - r) / d + 2f)
        else -> 60f * ((r - g) / d + 4f)
    }.let { if (it < 0f) it + 360f else it }
    return FtutterHsv(hue, if (max == 0f) 0f else d / max, max, a)
}

/** RGBA の欄に出す数（R・G・B は 0〜255、A は %）。 */
internal fun ftutterRgbaLabels(argb: Long): List<String> = listOf(
    ((argb ushr 16) and 0xFF).toString(), ((argb ushr 8) and 0xFF).toString(), (argb and 0xFF).toString(),
    "${(((argb ushr 24) and 0xFF) * 100 / 255.0).roundToInt()}%"
)

/** The picked colour across the screen being made again: four numbers (a fixed size); anything else is no colour. */
private val FtutterHsvSaver = com.valoser.futacha.shared.util.boundedListSaver<FtutterHsv>(
    save = { listOf(it.hue, it.saturation, it.value, it.alpha) },
    restore = { saved ->
        val numbers = saved.filterIsInstance<Float>()
        if (numbers.size == 4 && saved.size == 4) FtutterHsv(numbers[0], numbers[1], numbers[2], numbers[3]) else null
    }
)

/** A colour as it is read out: `#RRGGBB`, with the alpha in front (`#AARRGGBB`) when it is not opaque. */
internal fun ftutterColorText(argb: Long): String {
    val alpha = (argb ushr 24) and 0xFF
    val rgb = (argb and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')
    return if (alpha == 0xFFL) "#$rgb" else "#${alpha.toString(16).uppercase().padStart(2, '0')}$rgb"
}

/**
 * M51：原作の色個別設定の色を選ぶダイアログ。題と「RGB」「テーマカラー」の切り替え、
 * RGB は色の面・色相の帯・透明度の帯・選んだ色の丸と R・G・B・A の数、テーマカラーは今の配色の19色。
 * ボタンは「リセット」「OK」だけで、戻るは保存せずに閉じる。
 */
@Composable
internal fun FtutterColorPickerDialog(title: String, initial: Color, onReset: () -> Unit, onOk: (Long) -> Unit, onDismiss: () -> Unit) {
    // Kept across the screen being made again (a rotation, a theme change, the process reclaimed), so the colour being
    // chosen and its tab are still there; before, both went back to the start.
    var hsv by rememberSaveable(stateSaver = FtutterHsvSaver) { mutableStateOf(ftutterHsvOf(initial.toArgb().toLong() and 0xFFFFFFFFL)) }
    var themeTab by rememberSaveable { mutableStateOf(false) }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("ftutter-color-picker"), horizontalAlignment = Alignment.CenterHorizontally) {
                FtutterPickerTabs(themeTab) { themeTab = it }
                Spacer(Modifier.height(16.dp))
                if (themeTab) FtutterThemeColorSwatches(hsv.toArgb()) { hsv = ftutterHsvOf(it) }
                else FtutterRgbPicker(hsv) { hsv = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onOk(hsv.toArgb()) }, modifier = Modifier.testTag("ftutter-color-ok")) { Text("OK") }
        },
        dismissButton = {
            TextButton(onClick = onReset, modifier = Modifier.testTag("ftutter-color-reset")) { Text("リセット") }
        }
    ) }
}

@Composable
private fun FtutterPickerTabs(themeTab: Boolean, onSelect: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.background(scheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(2.dp)) {
        listOf(false to "RGB", true to "テーマカラー").forEach { (theme, label) ->
            val selected = theme == themeTab
            Box(
                Modifier.width(110.dp).background(if (selected) scheme.surface else Color.Transparent, RoundedCornerShape(8.dp))
                    .clickable { onSelect(theme) }.semantics { role = Role.Tab; this.selected = selected }.padding(vertical = 6.dp)
                    .testTag(if (theme) "ftutter-color-tab-theme" else "ftutter-color-tab-rgb"),
                contentAlignment = Alignment.Center
            ) { Text(label, color = scheme.onSurface, fontSize = 14.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal) }
        }
    }
}

@Composable
private fun FtutterRgbPicker(hsv: FtutterHsv, onChange: (FtutterHsv) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val current = hsv.toArgb()
    // 色の面（横が彩度、縦が明度）。
    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f).testTag("ftutter-color-plane")) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        fun pick(p: Offset) = onChange(hsv.copy(saturation = ftutterPickerFraction(p.x, w), value = 1f - ftutterPickerFraction(p.y, h)))
        // The taps and drags outlive a composition: they pick through the newest size and colour.
        val latestPick by androidx.compose.runtime.rememberUpdatedState { p: Offset -> pick(p) }
        Canvas(Modifier.matchParentSize()
            .pointerInput(hsv.hue, hsv.alpha) { detectTapGestures { latestPick(it) } }
            .pointerInput(hsv.hue, hsv.alpha) { detectDragGestures { change, _ -> latestPick(change.position) } }
            // Without touch (a screen reader, a switch): each axis of the square steps up and down by actions.
            .semantics {
                contentDescription = "色の面"
                stateDescription = "彩度 ${ftutterPercent(hsv.saturation)}%、明度 ${ftutterPercent(hsv.value)}%"
                customActions = ftutterPlaneActions(hsv, onChange)
            }) {
            drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hsv.hue % 360f, 1f, 1f))))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
            drawCircle(Color.Black, radius = 14.dp.toPx(), center = Offset(hsv.saturation * size.width, (1f - hsv.value) * size.height),
                style = Stroke(1.5.dp.toPx()))
        }
    }
    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp).background(Color(current.toInt()), CircleShape).border(1.dp, scheme.outlineVariant, CircleShape)
            .testTag("ftutter-color-preview"))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            FtutterPickerBar("ftutter-color-hue", "色相", "${hsv.hue.roundToInt()}度", hsv.hue / 360f,
                Brush.horizontalGradient((0..6).map { Color.hsv((it * 60f) % 360f, 1f, 1f) })) { onChange(hsv.copy(hue = it * 360f)) }
            Spacer(Modifier.height(16.dp))
            FtutterPickerBar("ftutter-color-alpha", "透明度", "${ftutterPercent(hsv.alpha)}%", hsv.alpha,
                Brush.horizontalGradient(listOf(Color(current.toInt()).copy(alpha = 0f), Color(current.toInt()).copy(alpha = 1f))), checker = true) {
                onChange(hsv.copy(alpha = it))
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Bottom) {
        Text("RGB", color = scheme.onSurface, fontSize = 17.sp)
        listOf("R", "G", "B", "A").zip(ftutterRgbaLabels(current)).forEach { (name, number) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.testTag("ftutter-color-$name")) {
                Text(name, color = scheme.onSurface, fontSize = 17.sp)
                Text(number, color = scheme.onSurface, fontSize = 15.sp)
            }
        }
    }
}

/** 色相・透明度の帯。押した所・動かした所の割合（0〜1）を返す。 */
@Composable
private fun FtutterPickerBar(
    tag: String,
    label: String,
    state: String,
    fraction: Float,
    brush: Brush,
    checker: Boolean = false,
    onChange: (Float) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(28.dp).testTag(tag)) {
        val w = constraints.maxWidth.toFloat()
        // The gestures outlive this composition: they call the latest onChange (which holds the latest saturation and
        // value; the first one put them back to the values at opening) and the latest width (audit C3).
        val latestOnChange by androidx.compose.runtime.rememberUpdatedState(onChange)
        val latestWidth by androidx.compose.runtime.rememberUpdatedState(w)
        Canvas(Modifier.matchParentSize()
            .pointerInput(Unit) { detectTapGestures { latestOnChange(ftutterPickerFraction(it.x, latestWidth)) } }
            .pointerInput(Unit) { detectDragGestures { change, _ -> latestOnChange(ftutterPickerFraction(change.position.x, latestWidth)) } }
            // Without touch: a slider a screen reader sets and steps, and the same steps as actions.
            .semantics {
                contentDescription = label
                stateDescription = state
                progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
                setProgress { latestOnChange(it.coerceIn(0f, 1f)); true }
                customActions = listOf(
                    CustomAccessibilityAction("${label}を上げる") { latestOnChange(ftutterStep(fraction, +1)); true },
                    CustomAccessibilityAction("${label}を下げる") { latestOnChange(ftutterStep(fraction, -1)); true },
                )
            }) {
            val barHeight = 10.dp.toPx()
            val top = (size.height - barHeight) / 2
            if (checker) {
                val cell = barHeight / 2
                var x = 0f
                var i = 0
                while (x < size.width) {
                    drawRect(if (i % 2 == 0) Color.LightGray else Color.White, Offset(x, top), androidx.compose.ui.geometry.Size(cell, cell))
                    drawRect(if (i % 2 == 0) Color.White else Color.LightGray, Offset(x, top + cell), androidx.compose.ui.geometry.Size(cell, cell))
                    x += cell; i++
                }
            }
            drawRoundRect(brush, Offset(0f, top), androidx.compose.ui.geometry.Size(size.width, barHeight),
                androidx.compose.ui.geometry.CornerRadius(barHeight / 2))
            val center = Offset(fraction.coerceIn(0f, 1f) * size.width, size.height / 2)
            drawCircle(Color.White, radius = size.height / 2, center = center)
            drawCircle(Color.LightGray, radius = size.height / 2, center = center, style = Stroke(1.dp.toPx()))
        }
    }
}

/**
 * 原作の「テーマカラー」：今の配色の役割の19色（4列、最後の行は左が空き）。読み上げは役割の名前、色の値、選んでいるか
 * （同じ色の別の役割も名前で分かる）。前は位置の番号だけで、17 が欠けていた。
 */
@Composable
private fun FtutterThemeColorSwatches(current: Long, onPick: (Long) -> Unit) {
    val s = MaterialTheme.colorScheme
    val rows = listOf(
        listOf("主色" to s.primary, "主色の上の文字" to s.onPrimary, "主色の入れ物" to s.primaryContainer, "主色の入れ物の上の文字" to s.onPrimaryContainer),
        listOf("副色" to s.secondary, "副色の上の文字" to s.onSecondary, "副色の入れ物" to s.secondaryContainer, "副色の入れ物の上の文字" to s.onSecondaryContainer),
        listOf("第三の色" to s.tertiary, "第三の色の上の文字" to s.onTertiary, "第三の色の入れ物" to s.tertiaryContainer, "第三の色の入れ物の上の文字" to s.onTertiaryContainer),
        listOf("面" to s.surface, "面の上の文字" to s.onSurface, "面の別の色" to s.surfaceVariant, "面の別の色の上の文字" to s.onSurfaceVariant),
        listOf(null, "輪郭" to s.outline, "輪郭の別の色" to s.outlineVariant, "反転した主色" to s.inversePrimary)
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEachIndexed { c, swatch ->
                    if (swatch == null) Spacer(Modifier.size(56.dp))
                    else {
                        val (role, color) = swatch
                        val argb = color.toArgb().toLong() and 0xFFFFFFFFL
                        Box(
                            Modifier.size(56.dp).background(color, RoundedCornerShape(10.dp))
                                .clickable { onPick(argb) }
                                .semantics {
                                    contentDescription = "テーマカラー $role ${ftutterColorText(argb)}"
                                    selected = argb == current
                                }
                                .testTag("ftutter-theme-color-${r * 4 + c}")
                        )
                    }
                }
            }
        }
    }
}

/** The share of [length] that [position] is at, 0 to 1. A bar of no width gives 0, not NaN (audit C3). */
internal fun ftutterPickerFraction(position: Float, length: Float): Float =
    if (length <= 0f || position.isNaN()) 0f else (position / length).coerceIn(0f, 1f)

/** One step of a picker's value without touch: a twentieth of the range, kept in 0 to 1. */
internal const val FTUTTER_PICKER_STEP = 0.05f

internal fun ftutterStep(fraction: Float, direction: Int): Float = (fraction + direction * FTUTTER_PICKER_STEP).coerceIn(0f, 1f)

private fun ftutterPercent(fraction: Float): Int = (fraction.coerceIn(0f, 1f) * 100).roundToInt()

/** The square's two axes as actions: saturation across, brightness down. */
private fun ftutterPlaneActions(hsv: FtutterHsv, onChange: (FtutterHsv) -> Unit): List<CustomAccessibilityAction> = listOf(
    CustomAccessibilityAction("彩度を上げる") { onChange(hsv.copy(saturation = ftutterStep(hsv.saturation, +1))); true },
    CustomAccessibilityAction("彩度を下げる") { onChange(hsv.copy(saturation = ftutterStep(hsv.saturation, -1))); true },
    CustomAccessibilityAction("明度を上げる") { onChange(hsv.copy(value = ftutterStep(hsv.value, +1))); true },
    CustomAccessibilityAction("明度を下げる") { onChange(hsv.copy(value = ftutterStep(hsv.value, -1))); true },
)
