package com.ehviewer.core.ui.component

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderDefaults.drawStopIndicator
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.util.fastRoundToInt

// Keep one Material state for the gesture. Only user input may call the owner.
class IntSliderState(initial: Int, private val range: IntRange, steps: Int) {
    init {
        require(!range.isEmpty() && steps >= 0)
    }

    internal val material = SliderState(initial.coerceIn(range).toFloat(), steps, range.first.toFloat()..range.last.toFloat())
    private var lastExternal = initial

    init {
        material.value = initial.toFloat()
    }

    val value: Int get() = material.value.fastRoundToInt().coerceIn(range)

    fun sync(external: Int) {
        if (external != lastExternal) {
            lastExternal = external
            material.value = external.coerceIn(range).toFloat()
        }
    }

    fun change(input: Float, onChange: (Int) -> Unit) {
        if (!input.isFinite()) return
        val previous = value
        material.value = input
        val next = value
        if (material.steps == 0) material.value = next.toFloat()
        if (next != previous) onChange(next)
    }
}

@Composable
fun Slider(
    value: Int,
    onValueChange: (Int) -> Unit,
    valueRange: IntRange,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    steps: Int = (valueRange.last - valueRange.first - 1).coerceAtLeast(0),
    maxTickCount: Int = defaultMaxTickCount(),
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors = SliderDefaults.colors(),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val state = remember(valueRange, steps) { IntSliderState(value, valueRange, steps) }
    SideEffect { state.sync(value) }
    Slider(
        state = state.material,
        onValueChange = { state.change(it, onValueChange) },
        modifier = modifier,
        enabled = enabled && valueRange.first != valueRange.last,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        interactionSource = interactionSource,
        track = { sliderState ->
            SliderDefaults.Track(
                sliderState = sliderState,
                trackCornerSize = Dp.Unspecified,
                enabled = enabled,
                colors = colors,
                drawTick = if (steps < maxTickCount) {
                    { offset, color ->
                        drawStopIndicator(offset = offset, color = color, size = SliderDefaults.TickSize)
                    }
                } else {
                    NoOpDrawTick
                },
            )
        },
    )
}

@Composable
fun defaultMaxTickCount() = with(LocalDensity.current) {
    LocalWindowInfo.current.containerSize.width / (SliderDefaults.TickSize.toPx() * 2.5f).toInt()
}

private val NoOpDrawTick: DrawScope.(Offset, Color) -> Unit = { _, _ -> }
