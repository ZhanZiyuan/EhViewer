package com.hippo.ehviewer.ui.settings

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import com.ehviewer.core.i18n.R
import com.ehviewer.core.util.launch
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.main.NavigationIcon
import com.hippo.ehviewer.ui.openBrowser
import com.hippo.ehviewer.ui.tools.awaitSelectItem
import com.mikepenz.aboutlibraries.ui.compose.android.produceLibraries
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer
import com.mikepenz.aboutlibraries.ui.compose.style.LibraryActionBadges
import com.mikepenz.aboutlibraries.ui.compose.variant.LibrariesVariant
import com.mikepenz.aboutlibraries.ui.compose.variant.LibraryActionKind
import com.mikepenz.aboutlibraries.ui.compose.variant.LibraryActionMode
import com.mikepenz.aboutlibraries.ui.compose.variant.LibraryBadges
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import java.net.URI
import java.net.URISyntaxException

internal fun libraryUrl(raw: String?): String? {
    val url = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val uri = try {
        URI(url)
    } catch (_: URISyntaxException) {
        return null
    }
    return url.takeIf {
        (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
            !uri.host.isNullOrEmpty() && uri.rawUserInfo == null && uri.port in -1..65535
    }
}

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.LicenseScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(id = R.string.license)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        val libraries by produceLibraries(com.hippo.ehviewer.R.raw.aboutlibraries)
        LibrariesContainer(
            libraries = libraries,
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = paddingValues,
            variant = LibrariesVariant.Refined,
            badges = LibraryBadges(funding = false),
            actionMode = LibraryActionMode.Icons,
            actionLabels = LibraryActionBadges(
                sponsorEnabled = false,
                source = stringResource(R.string.settings_about_source),
                website = stringResource(R.string.homepage),
                viewLicense = stringResource(R.string.license),
            ),
            licenseDialogConfirmText = stringResource(android.R.string.ok),
            onActionClick = { library, kind ->
                when (kind) {
                    LibraryActionKind.Source -> libraryUrl(library.scm?.url)?.let { openBrowser(it) }
                    LibraryActionKind.Website -> libraryUrl(library.website)?.let { openBrowser(it) }
                    LibraryActionKind.Sponsor -> Unit
                    LibraryActionKind.License -> {
                        val links = library.licenses.mapNotNull { license -> libraryUrl(license.url)?.let { license.name to it } }
                        if (links.isEmpty() && library.licenses.firstOrNull()?.url.isNullOrBlank()) {
                            // Let AboutLibraries show the bundled license text only when there is no external URL.
                            return@LibrariesContainer false
                        }
                        if (links.isNotEmpty()) {
                            launch {
                                val index = if (links.size == 1) 0 else awaitSelectItem(links.map { it.first }, R.string.license)
                                openBrowser(links[index].second)
                            }
                        }
                    }
                }
                true
            },
        )
    }
}
