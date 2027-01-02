package com.hippo.ehviewer.ui.screen

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AppBarWithSearch
import androidx.compose.material3.ExpandedFullScreenSearchBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarDefaults.InputField
import androidx.compose.material3.SearchBarScrollBehavior
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.dao.SearchDao
import com.ehviewer.core.database.model.Search
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.TagNamespace
import com.ehviewer.core.ui.util.ifNotNullThen
import com.ehviewer.core.ui.util.ifTrueThen
import com.ehviewer.core.ui.util.thenIf
import com.hippo.ehviewer.EhApplication.Companion.searchDatabase
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhTagDatabase
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.ui.LocalNavDrawerState
import com.hippo.ehviewer.ui.destinations.ImageSearchScreenDestination
import com.hippo.ehviewer.ui.tools.DialogState
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.ui.tools.rememberCompositionActiveState
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import moe.tarsin.navigate

fun interface SuggestionProvider {
    suspend fun providerSuggestions(text: String): List<Suggestion>
}

abstract class Suggestion(private val source: String = "provider") {
    abstract val keyword: String
    internal val key: String get() = "$source:$keyword"
    open val hint: String? = null
    abstract fun onClick()
    open val canDelete: Boolean = false
    open val canOpenDirectly: Boolean = false
}

internal suspend fun Flow<String>.collectSuggestions(
    load: suspend (String) -> List<Suggestion>,
    publish: (List<Suggestion>) -> Unit,
) = collectLatest { query ->
    val results = load(query)
    currentCoroutineContext().ensureActive()
    publish(results.distinctBy { it.key })
}

suspend fun SearchDao.suggestions(prefix: String, limit: Int) = (if (prefix.isBlank()) list(limit) else rawSuggestions(prefix, limit))

@Composable
internal fun rememberSearchBarScrollBehavior(): SearchBarScrollBehavior {
    val behavior = SearchBarDefaults.enterAlwaysSearchBarScrollBehavior()
    return remember(behavior) {
        object : SearchBarScrollBehavior by behavior {
            // Let the list consume scrolling once. Material follows its consumed delta in onPostScroll.
            override val nestedScrollConnection = object : NestedScrollConnection by behavior.nestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource) = Offset.Zero
            }
        }
    }
}

internal val SearchBarScrollBehavior.overHalf
    get() = scrollState.scrollOffset < scrollState.scrollOffsetLimit / 2

internal val SearchBarState.active
    get() = currentValue == SearchBarValue.Expanded || targetValue == SearchBarValue.Expanded || isAnimating

// The measured scroll range includes the status bar. Keep the list inset stable as the bar slides.
internal fun searchTopPx(limit: Float, measured: Float): Float = if (limit.isFinite() && limit > -Float.MAX_VALUE && limit < 0f) -limit else measured.coerceAtLeast(0f)

internal fun shouldAnchorSuggestions(index: Int, offset: Int, before: String?, after: String?) = index == 0 && offset == 0 && before != after

@Composable
context(_: DialogState, _: DestinationsNavigator)
fun SearchBarScreen(
    onApplySearch: (String) -> Unit,
    searchBarState: SearchBarState,
    scrollBehavior: SearchBarScrollBehavior,
    title: String?,
    searchFieldHint: String,
    searchFieldState: TextFieldState = rememberTextFieldState(),
    suggestionProvider: SuggestionProvider? = null,
    localSearch: Boolean = true,
    trailingIcon: @Composable () -> Unit = {},
    filter: @Composable (() -> Unit)? = null,
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val expanded = searchBarState.active
    var mSuggestionList by remember { mutableStateOf(emptyList<Suggestion>()) }
    val listState = rememberLazyListState()
    var historyRevision by remember { mutableIntStateOf(0) }
    val mSearchDatabase = searchDatabase.searchDao()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val animateItems by Settings.animateItems.collectAsState()

    class TagSuggestion(
        override val hint: String?,
        override val keyword: String,
    ) : Suggestion("tag") {
        override fun onClick() {
            val query = searchFieldState.text.toString()
            val (index, keyword) = if (localSearch) {
                query.lastIndexOf(' ') to
                    "${keyword.substringAfter(':')} "
            } else {
                query.lastIndexOfAny(TagTerminators) to
                    if (keyword.endsWith(':')) keyword else "${wrapTagKeyword(keyword)} "
            }
            val keywords = if (index == -1) {
                keyword
            } else {
                "${query.substring(0, index + 1).trimEnd()} $keyword"
            }
            searchFieldState.setTextAndPlaceCursorAtEnd(keywords)
        }
    }

    class KeywordSuggestion(
        override val keyword: String,
    ) : Suggestion("history") {
        override val canDelete = true
        override fun onClick() {
            searchFieldState.setTextAndPlaceCursorAtEnd(keyword)
        }
    }

    suspend fun loadSuggestions(query: String): List<Suggestion> = with(context) {
        buildList {
            suggestionProvider?.let { addAll(it.providerSuggestions(query)) }
            mSearchDatabase.suggestions(query, 128).forEach { add(KeywordSuggestion(it)) }
            val index = if (localSearch) query.lastIndexOf(' ') else query.lastIndexOfAny(TagTerminators)
            val keyword = query.substring(index + 1).trimStart()
            if (keyword.isNotEmpty()) {
                EhTagDatabase.suggestion(keyword, Settings.showTagTranslations.value).take(50)
                    .forEach { add(TagSuggestion(it.hint, it.tag)) }
            }
        }
    }

    if (expanded) {
        LaunchedEffect(searchFieldState, historyRevision) {
            snapshotFlow { searchFieldState.text.toString() }.collectSuggestions(::loadSuggestions) { results ->
                // Do not anchor the old first key above a newly prepended suggestion.
                val before = mSuggestionList.firstOrNull()?.key
                val after = results.firstOrNull()?.key
                if (shouldAnchorSuggestions(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, before, after)) {
                    listState.requestScrollToItem(0)
                }
                mSuggestionList = results
            }
        }
    }

    fun hideSearchView() {
        scope.launch { searchBarState.animateToCollapsed() }
    }

    fun onApplySearch() {
        // May have invalid whitespaces if pasted from clipboard, replace them with spaces
        val query = searchFieldState.text.trim().replace(WhitespaceRegex, " ")
        if (query.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                mSearchDatabase.deleteQuery(query)
                val search = Search(System.currentTimeMillis(), query)
                mSearchDatabase.insert(search)
            }
        }
        onApplySearch(query)
    }

    fun deleteKeyword(keyword: String) {
        scope.launch {
            awaitConfirmationOrCancel(confirmText = R.string.delete) {
                Text(text = stringResource(id = R.string.delete_search_history, keyword))
            }
            mSearchDatabase.deleteQuery(keyword)
            historyRevision++
        }
    }

    val activeState = rememberCompositionActiveState()
    val inputField = @Composable {
        InputField(
            textFieldState = searchFieldState,
            searchBarState = searchBarState,
            onSearch = {
                hideSearchView()
                onApplySearch()
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                val contentActive by activeState.state
                val text = title.takeUnless { expanded || contentActive } ?: searchFieldHint
                Text(text, overflow = TextOverflow.Ellipsis, maxLines = 1)
            },
            leadingIcon = {
                if (expanded) {
                    IconButton(onClick = { hideSearchView() }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.AutoMirrored.Default.ArrowBack, contentDescription = stringResource(androidx.appcompat.R.string.abc_action_bar_up_description))
                    }
                } else {
                    val drawerState = LocalNavDrawerState.current
                    IconButton(onClick = { scope.launch { drawerState.open() } }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.Menu, contentDescription = stringResource(R.string.action_menu))
                    }
                }
            },
            trailingIcon = {
                if (expanded) {
                    AnimatedContent(targetState = searchFieldState.text.isNotEmpty()) { hasText ->
                        if (hasText) {
                            IconButton(onClick = { searchFieldState.clearText() }, shapes = IconButtonDefaults.shapes()) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(androidx.appcompat.R.string.abc_searchview_description_clear))
                            }
                        } else {
                            IconButton(onClick = { navigate(ImageSearchScreenDestination) }, shapes = IconButtonDefaults.shapes()) {
                                Icon(Icons.Default.ImageSearch, contentDescription = stringResource(R.string.image_search))
                            }
                        }
                    }
                } else {
                    Row {
                        trailingIcon()
                    }
                }
            },
        )
    }
    Scaffold(
        topBar = {
            AppBarWithSearch(
                state = searchBarState,
                inputField = inputField,
                contentPadding = PaddingValues(horizontal = 8.dp),
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                colors = SearchBarDefaults.appBarWithSearchColors(
                    appBarContainerColor = Color.Transparent,
                    scrolledAppBarContainerColor = Color.Transparent,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = floatingActionButton,
    ) { padding ->
        val density = LocalDensity.current
        val insets = remember(padding, density, scrollBehavior) {
            object : PaddingValues by padding {
                override fun calculateTopPadding() = with(density) {
                    searchTopPx(scrollBehavior.scrollState.scrollOffsetLimit, padding.calculateTopPadding().toPx()).toDp()
                }
            }
        }
        content(insets)
    }
    ExpandedFullScreenSearchBar(
        state = searchBarState,
        inputField = inputField,
    ) {
        activeState.Anchor()
        filter?.invoke()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
        ) {
            items(mSuggestionList, key = { it.key }) {
                ListItem(
                    supportingContent = it.hint.ifNotNullThen { Text(text = it.hint!!) },
                    leadingContent = it.canOpenDirectly.ifTrueThen {
                        Icon(
                            imageVector = Icons.AutoMirrored.Default.MenuBook,
                            contentDescription = null,
                        )
                    },
                    trailingContent = it.canDelete.ifTrueThen {
                        IconButton(onClick = { deleteKeyword(it.keyword) }, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.delete),
                            )
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    onClick = it::onClick,
                    modifier = Modifier.thenIf(animateItems) { animateItem() },
                    content = { Text(text = it.keyword) },
                )
            }
        }
    }
}

fun wrapTagKeyword(keyword: String, translate: Boolean = false): String = run {
    val tag = keyword.substringAfter(':')
    val prefix = keyword.dropLast(tag.length + 1)
    if (translate) {
        val namespacePrefix = TagNamespace.from(prefix)?.prefix
        val newPrefix = EhTagDatabase.getTranslation(tag = prefix) ?: prefix
        val newTag = EhTagDatabase.getTranslation(namespacePrefix, tag) ?: tag
        "$newPrefix：$newTag"
    } else if (keyword.contains(' ')) {
        "$prefix:\"$tag$\""
    } else {
        "$keyword$"
    }
}

private val TagTerminators = charArrayOf('"', '$')
private val WhitespaceRegex = Regex("\\s+")
