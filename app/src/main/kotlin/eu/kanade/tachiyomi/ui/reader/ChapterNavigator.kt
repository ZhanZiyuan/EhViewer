package eu.kanade.tachiyomi.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.RollingNumber
import com.ehviewer.core.ui.component.RollingNumberPlaceholder
import com.ehviewer.core.ui.component.Slider
import com.ehviewer.core.ui.component.defaultMaxTickCount
import com.ehviewer.core.ui.component.rememberTextStyleNumberMaxSize
import com.ehviewer.core.ui.util.HapticFeedbackType
import com.ehviewer.core.ui.util.LocalWindowSizeClass
import com.ehviewer.core.ui.util.isExpanded
import com.ehviewer.core.ui.util.rememberHapticFeedback

@Composable
fun ChapterNavigator(
    isRtl: Boolean,
    currentPage: Int,
    totalPages: Int,
    onSliderValueChange: (Int) -> Unit,
    onSliderValueChangeFinished: () -> Unit,
    containerColor: Color,
) = CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
    val windowSizeClass = LocalWindowSizeClass.current
    val horizontalPadding = if (windowSizeClass.isExpanded) 24.dp else 16.dp
    BoxWithConstraints(
        modifier = Modifier.padding(horizontal = horizontalPadding).clip(RoundedCornerShape(24.dp)).background(containerColor).padding(horizontal = 16.dp),
    ) {
        val labels = PageLabels(totalPages, rememberTextStyleNumberMaxSize(LocalTextStyle.current).width)
        val description = stringResource(R.string.go_to_hint, currentPage, totalPages)
        val steps = (totalPages - 2).coerceAtLeast(0)
        val maxTickCount = defaultMaxTickCount()
        val interactionSource = remember { MutableInteractionSource() }
        if (steps < maxTickCount) {
            val sliderDragged by interactionSource.collectIsDraggedAsState()
            val hapticFeedback = rememberHapticFeedback()
            LaunchedEffect(currentPage) {
                if (sliderDragged) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.MOVE)
                }
            }
        }
        val slider: @Composable (Modifier) -> Unit = { modifier ->
            Slider(
                modifier = modifier.padding(horizontal = 8.dp).semantics { stateDescription = description },
                value = currentPage,
                valueRange = 1..totalPages,
                steps = steps,
                onValueChange = onSliderValueChange,
                onValueChangeFinished = onSliderValueChangeFinished,
                maxTickCount = maxTickCount,
                interactionSource = interactionSource,
            )
        }
        if (labels.fitBesideSlider(maxWidth)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                labels.Number(currentPage)
                slider(Modifier.weight(1f))
                labels.Number(totalPages, rolling = false)
            }
        } else {
            Column {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    labels.Number(currentPage)
                    labels.Number(totalPages, rolling = false)
                }
                slider(Modifier.fillMaxWidth())
            }
        }
    }
}

internal class PageLabels(totalPages: Int, digitWidth: Dp) {
    val digits = totalPages.toString().length
    val width = digitWidth * digits

    // Leave room for the thumb, padding and a usable drag range at large font scales.
    fun fitBesideSlider(available: Dp) = available >= width * 2 + 96.dp
}

@Composable
private fun PageLabels.Number(page: Int, rolling: Boolean = true) {
    // Only the slider announces progress. The animation also contains off-screen digits.
    Box(Modifier.width(width).clearAndSetSemantics {}) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            if (rolling) {
                key(digits) { RollingNumber(page, length = digits) }
            } else {
                RollingNumberPlaceholder(page)
            }
        }
    }
}
