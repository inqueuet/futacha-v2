package com.valoser.futacha.shared.ui

import androidx.annotation.IntRange
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

/**
 * A slider driven by a value the caller owns, with the deprecated value overload's parameters (12-9).
 *
 * Material3 deprecated `Slider(value, onValueChange, ...)` for the [SliderState] overload. Its suggested replacement,
 * `rememberSliderState(value)`, takes the value only once: a value changed from outside (a reset, an undo, the video's
 * time) would no longer move the thumb. This keeps what the deprecated overload does (Material3 1.6.0-alpha01): one
 * state per `steps` and `valueRange`, given the caller's value on every composition, and the same default thumb and
 * track. DeprecationReplacementParityInstrumentedTest compares the two pixel for pixel and gesture for gesture.
 */
@Composable
internal fun ValueSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    @IntRange(from = 0) steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors = SliderDefaults.colors(),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val state = remember(steps, valueRange) { SliderState(value, steps, valueRange) }
    state.value = value
    Slider(
        state = state,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        interactionSource = interactionSource,
    )
}
