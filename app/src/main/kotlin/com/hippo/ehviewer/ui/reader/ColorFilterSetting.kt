package com.hippo.ehviewer.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brightness5
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.core.graphics.alpha
import androidx.core.graphics.blue
import androidx.core.graphics.green
import androidx.core.graphics.red
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.RollingNumber
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState

@Composable
fun ColorFilterSetting() = Column(modifier = Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
    val customBrightness = Settings.customBrightness.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.pref_custom_brightness),
        field = customBrightness,
    )
    AnimatedVisibility(visible = customBrightness.value) {
        val brightness = Settings.customBrightnessValue.asMutableState()
        SliderChoice(
            startSlot = { Icon(imageVector = Icons.Default.Brightness5, contentDescription = null) },
            endSlot = { RollingNumber(number = brightness.value, length = 3) },
            range = -75..100,
            value = brightness.value,
            onValueChange = { brightness.value = it },
        )
    }
    val colorFilter = Settings.colorFilter.asMutableState()
    SwitchChoice(
        title = stringResource(id = R.string.pref_custom_color_filter),
        field = colorFilter,
    )
    AnimatedVisibility(visible = colorFilter.value) {
        var color by Settings.colorFilterValue.asMutableState()
        Column {
            SliderChoice(
                startSlot = { Text(text = "R") },
                endSlot = { RollingNumber(number = color.red, length = 3) },
                range = 0..255,
                value = color.red,
                onValueChange = { color = color.withChannel(16, it) },
            )
            SliderChoice(
                startSlot = { Text(text = "G") },
                endSlot = { RollingNumber(number = color.green, length = 3) },
                range = 0..255,
                value = color.green,
                onValueChange = { color = color.withChannel(8, it) },
            )
            SliderChoice(
                startSlot = { Text(text = "B") },
                endSlot = { RollingNumber(number = color.blue, length = 3) },
                range = 0..255,
                value = color.blue,
                onValueChange = { color = color.withChannel(0, it) },
            )
            SliderChoice(
                startSlot = { Text(text = "A") },
                endSlot = { RollingNumber(number = color.alpha, length = 3) },
                range = 0..255,
                value = color.alpha,
                onValueChange = { color = color.withChannel(24, it) },
            )
        }
    }
    SpinnerChoice(
        title = stringResource(id = R.string.pref_color_filter_mode),
        entries = stringArrayResource(id = com.hippo.ehviewer.R.array.color_filter_modes),
        values = [0, 1, 2, 3, 4, 5],
        field = Settings.colorFilterMode.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_grayscale),
        field = Settings.grayScale.asMutableState(),
    )
    SwitchChoice(
        title = stringResource(id = R.string.pref_inverted_colors),
        field = Settings.invertedColors.asMutableState(),
    )
}

internal fun Int.withChannel(shift: Int, value: Int) = (this and (0xff shl shift).inv()) or (value.coerceIn(0, 255) shl shift)
