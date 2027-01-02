package com.hippo.ehviewer.ui.tools

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.input.ExpandPolicy
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.util.toRangeSet
import moe.tarsin.string

internal enum class BBCodeFormat(@StringRes val id: Int, val tag: String, val style: SpanStyle) {
    Bold(R.string.format_bold, "b", SpanStyle(fontWeight = FontWeight.Bold)),
    Italic(R.string.format_italic, "i", SpanStyle(fontStyle = FontStyle.Italic)),
    Underline(R.string.format_underline, "u", SpanStyle(textDecoration = TextDecoration.Underline)),
    Strikethrough(R.string.format_strikethrough, "s", SpanStyle(textDecoration = TextDecoration.LineThrough)),
    Url(R.string.format_url, "", SpanStyle()),
    Clear(R.string.format_plain, "", SpanStyle()),
    ;

    fun matches(span: SpanStyle) = when (this) {
        Bold -> span.fontWeight == FontWeight.Bold
        Italic -> span.fontStyle == FontStyle.Italic
        Underline -> span.textDecoration?.contains(TextDecoration.Underline) == true
        Strikethrough -> span.textDecoration?.contains(TextDecoration.LineThrough) == true
        Url, Clear -> false
    }
}

private data class Mark(val format: BBCodeFormat, val start: Int, val end: Int)

// Split composite HTML styles into independent marks so clearing one does not erase another.
private fun List<AnnotatedString.Range<SpanStyle>>.marks() = BBCodeFormat.entries.flatMap { format ->
    filter { it.start < it.end && format.matches(it.item) }.map { it.start..<it.end }.toRangeSet().map {
        Mark(format, it.start, it.endInclusive + 1)
    }
}

internal fun TextFieldState.loadComment(comment: AnnotatedString) {
    edit {
        getSpanStyles(TextRange(0, length)).forEach { removeStyle(it) }
        replace(0, length, comment.text)
        for (mark in comment.spanStyles.marks()) {
            addStyle(mark.format.style, TextRange(mark.start, mark.end), ExpandPolicy.AtEnd)
        }
        placeCursorAtEnd()
    }
    undoState.clearHistory()
}

internal fun TextFieldState.formatSelection(format: BBCodeFormat) {
    if (selection.collapsed) return
    edit {
        val range = TextRange(selection.min, selection.max)
        // Existing comments use visible URL text. Do not inject new markup or strip its styles.
        if (format == BBCodeFormat.Url) {
            selection = TextRange(range.max)
            return@edit
        }
        val styles = getSpanStyles(range)
        val toggleOff = styles.any { format.matches(it.spanStyle) && it.textRange.min <= range.min && it.textRange.max >= range.max }
        for (style in styles) {
            val same = format.matches(style.spanStyle)
            val decoration = format.style.textDecoration != null && style.spanStyle.textDecoration != null
            if (format != BBCodeFormat.Clear && !same && !decoration) continue
            val original = style.textRange
            val span = style.spanStyle
            val policy = style.expandPolicy
            removeStyle(style)
            if (original.min < range.min) addStyle(span, TextRange(original.min, range.min), policy)
            if (original.max > range.max) addStyle(span, TextRange(range.max, original.max), policy)
        }
        if (format != BBCodeFormat.Clear && !toggleOff) addStyle(format.style, range, ExpandPolicy.AtEnd)
        selection = TextRange(range.max)
    }
}

internal fun TextFieldState.toBBCode(): String {
    val plain = text.toString()
    val marks = textStyles.getSpanStyles(TextRange(0, plain.length)).marks()
    if (marks.isEmpty()) return plain
    val starts = marks.groupBy { it.start }
    val boundaries = marks.flatMap { listOf(it.start, it.end) }.toSortedSet()
    return buildString {
        var cursor = 0
        val stack = mutableListOf<Mark>()
        for (at in boundaries) {
            append(plain, cursor, at)
            cursor = at
            // Close inner tags before a crossing boundary and reopen only the surviving ones.
            val closing = stack.indexOfFirst { it.end == at }
            val opening = mutableListOf<Mark>()
            if (closing >= 0) {
                while (stack.size > closing) {
                    val mark = stack.removeAt(stack.lastIndex)
                    append("[/${mark.format.tag}]")
                    if (mark.end > at) opening.add(mark)
                }
                opening.reverse()
            }
            opening.addAll(starts[at].orEmpty())
            for (mark in opening.sortedByDescending { it.end }) {
                append("[${mark.format.tag}]")
                stack.add(mark)
            }
        }
        append(plain, cursor, plain.length)
    }
}

internal suspend fun <T> TextFieldState.submitComment(id: Long, post: suspend (String, Long) -> T): T {
    val result = post(toBBCode(), id)
    loadComment(AnnotatedString(""))
    return result
}

context(_: Context)
fun Modifier.addBBCodeTextContextMenuItems(state: TextFieldState): Modifier = appendTextContextMenuComponents {
    if (state.selection.collapsed) return@appendTextContextMenuComponents
    for (format in BBCodeFormat.entries) {
        item(key = format, label = string(format.id)) {
            state.formatSelection(format)
            close()
        }
    }
}.filterTextContextMenuComponents {
    when (it.key) {
        TextContextMenuKeys.CutKey,
        TextContextMenuKeys.CopyKey,
        TextContextMenuKeys.PasteKey,
        TextContextMenuKeys.SelectAllKey,
        is BBCodeFormat,
        -> true
        else -> false
    }
}
