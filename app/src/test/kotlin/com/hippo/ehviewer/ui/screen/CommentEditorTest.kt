package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.hippo.ehviewer.ui.tools.BBCodeFormat
import com.hippo.ehviewer.ui.tools.formatSelection
import com.hippo.ehviewer.ui.tools.loadComment
import com.hippo.ehviewer.ui.tools.submitComment
import com.hippo.ehviewer.ui.tools.toBBCode
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentEditorTest {
    private fun TextFieldState.format(start: Int, end: Int, format: BBCodeFormat) {
        edit { selection = TextRange(start, end) }
        formatSelection(format)
    }

    @Test
    fun crossingStylesAreBalancedAndReversedSelectionCanClearOnlyTheMiddle() {
        val state = TextFieldState("abcdef")
        state.format(0, 4, BBCodeFormat.Bold)
        state.format(6, 2, BBCodeFormat.Italic)
        assertEquals("[b]ab[i]cd[/i][/b][i]ef[/i]", state.toBBCode())
        state.format(5, 1, BBCodeFormat.Clear)
        assertEquals("[b]a[/b]bcde[i]f[/i]", state.toBBCode())
        assertEquals(TextRange(5), state.selection)
    }

    @Test
    fun oldCommentsKeepLinkLabelsNestedStylesAndEmojiAcrossPartialEdits() {
        val state = TextFieldState()
        val old = buildAnnotatedString {
            append("中😀文")
            addLink(LinkAnnotation.Url("https://example.org"), 0, length)
            addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic), 0, length)
            addStyle(SpanStyle(textDecoration = TextDecoration.Underline), 1, 3)
        }
        state.loadComment(old)
        assertFalse(state.undoState.canUndo)
        assertEquals("[b][i]中[u]😀[/u]文[/i][/b]", state.toBBCode())
        state.format(3, 1, BBCodeFormat.Bold)
        assertEquals("[i][b]中[/b][u]😀[/u][b]文[/b][/i]", state.toBBCode())
        state.format(1, 3, BBCodeFormat.Strikethrough)
        assertEquals("[i][b]中[/b][s]😀[/s][b]文[/b][/i]", state.toBBCode())
        state.loadComment(AnnotatedString("next"))
        assertEquals("next", state.toBBCode())
        assertFalse(state.undoState.canUndo)
    }

    @Test
    fun restoredDraftKeepsUrlTextFormattingAndSelectionDirection() {
        val draft = TextFieldState("https://example.org")
        draft.format(0, draft.text.length, BBCodeFormat.Underline)
        draft.format(draft.text.length, 0, BBCodeFormat.Url)
        draft.edit { selection = TextRange(length, 0) }
        val saved = with(TextFieldState.Saver) { SaverScope { true }.save(draft) }
        val restored = requireNotNull(TextFieldState.Saver.restore(requireNotNull(saved)))
        assertEquals(TextRange(draft.text.length, 0), restored.selection)
        assertEquals("[u]https://example.org[/u]", restored.toBBCode())
    }

    @Test
    fun pasteUndoAndReplacementPreserveTheSurroundingStyle() {
        val state = TextFieldState("甲乙")
        state.format(0, 2, BBCodeFormat.Bold)
        state.edit { replace(1, 1, "中文😀") }
        assertEquals("[b]甲中文😀乙[/b]", state.toBBCode())
        state.undoState.undo()
        assertEquals("[b]甲乙[/b]", state.toBBCode())
        state.undoState.redo()
        state.edit { replace(1, 5, "改") }
        assertEquals("[b]甲改乙[/b]", state.toBBCode())
        state.format(1, 1, BBCodeFormat.Clear)
        assertEquals("[b]甲改乙[/b]", state.toBBCode())
    }

    @Test
    fun failedEditCanBeRetriedWithTheSameTargetAndAnUpdatedDraft() = runBlocking {
        val state = TextFieldState("draft")
        state.format(0, 5, BBCodeFormat.Underline)
        val requests = mutableListOf<Pair<Long, String>>()
        val result = runCatching {
            state.submitComment(42L) { body, id ->
                requests.add(id to body)
                throw IOException()
            }
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals("[u]draft[/u]", state.toBBCode())
        state.edit { append("!") }
        state.submitComment(42L) { body, id -> requests.add(id to body) }
        assertEquals(listOf(42L to "[u]draft[/u]", 42L to "[u]draft![/u]"), requests)
        assertEquals("", state.toBBCode())
        assertFalse(state.undoState.canUndo)
    }
}
