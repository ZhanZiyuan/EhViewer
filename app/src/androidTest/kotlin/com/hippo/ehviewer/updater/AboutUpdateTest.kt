package com.hippo.ehviewer.updater

import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import com.ehviewer.core.i18n.R
import com.ehviewer.core.preferences.PrefDelegate
import com.ehviewer.core.preferences.edit
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.download.setDownloadLocation
import com.hippo.ehviewer.ui.MainActivity
import java.io.File
import java.util.regex.Pattern
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutUpdateTest {
    @Test fun dailyChannelWorksWithoutATokenPreference() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val channelTitle = context.getString(R.string.use_ci_update_channel)
        fun preference(text: String): UiObject2 {
            device.waitForIdle()
            var control = requireNotNull(device.wait(Until.findObject(By.text(text)), 10_000)) { "Missing preference: $text" }
            while (!control.isClickable) control = requireNotNull(control.parent) { "Preference is not clickable: $text" }
            assertTrue("Disabled preference: $text", control.isEnabled)
            return control
        }
        fun clickPreference(text: String) {
            assertTrue("Click rejected: $text", preference(text).accessibilityNodeInfo.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
        fun toggleChannel(expected: Boolean) {
            // Observe the initial value before dispatching the action. Keep collection off the
            // instrumentation event loop, which UiAutomator blocks while waiting for UI events.
            runBlocking {
                withTimeout(5_000) {
                    val ready = CompletableDeferred<Unit>()
                    val changed = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        Settings.useCIUpdateChannel.valueFlow().onEach {
                            if (it == !expected) ready.complete(Unit)
                        }.first { it == expected }
                    }
                    ready.await()
                    assertEquals("Unexpected initial switch state", !expected, preference(channelTitle).isChecked)
                    clickPreference(channelTitle)
                    assertEquals(expected, changed.await())
                }
            }
            assertTrue("Switch did not render $expected", preference(channelTitle).wait(Until.checked(expected), 5_000))
        }
        fun setAppLinkNoticeDismissed(dismissed: Boolean) {
            Settings.appLinkVerifyTip = dismissed
            runBlocking {
                withTimeout(5_000) {
                    Settings.data.first { Settings.appLinkVerifyTip == dismissed }
                }
            }
        }
        val saved = runBlocking { Settings.snapshot() }
        val channel = saved[Settings.useCIUpdateChannel]
        val appLinkNoticeDismissed = Settings.appLinkVerifyTip
        runBlocking { setDownloadLocation(File(context.cacheDir, "about-smoke-downloads").apply { mkdirs() }.toOkioPath()) }
        Settings.edit(blocking = true) {
            it[needSignIn] = false
            it[updateIntervalDays] = 0
            it[launchPage] = 0
            it[recentDownloadLabel] = ""
        }
        try {
            // Domain verification can display a modal while this test navigates to Settings.
            setAppLinkNoticeDismissed(true)
            // MainActivity is singleTask. Give this test its own fresh activity stack without
            // clearing preferences, including when the platform rotation test ran first.
            val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                try {
                    assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName).depth(0)), 15_000))
                    val mainTitles = listOf(
                        context.getString(R.string.app_name),
                        context.getString(R.string.homepage),
                        context.getString(R.string.downloads),
                        context.getString(R.string.scene_download_title, context.getString(R.string.download_all)),
                    ).joinToString("|", transform = Pattern::quote)
                    assertTrue("Main content is not ready", device.wait(Until.hasObject(By.pkg(context.packageName).text(Pattern.compile(mainTitles))), 15_000))
                    val window = Rect()
                    scenario.onActivity { activity ->
                        val decor = activity.window.decorView
                        val location = IntArray(2)
                        decor.getLocationOnScreen(location)
                        val (left, top) = location
                        window.set(left, top, left + decor.width, top + decor.height)
                    }
                    // Keep the test gesture within the activity window, away from system navigation.
                    assertFalse("App window has no bounds", window.isEmpty)
                    val y = window.centerY()
                    val start = window.left + window.width() / 4
                    val end = window.right - window.width() / 4
                    assertTrue("Drawer gesture rejected", device.swipe(start, y, end, y, 30))
                    val settingsTitle = context.getString(R.string.settings)
                    if (!device.wait(Until.hasObject(By.pkg(context.packageName).text(settingsTitle)), 3_000)) {
                        assertTrue(UiScrollable(UiSelector().packageName(context.packageName).scrollable(true)).scrollTextIntoView(settingsTitle))
                    }
                    clickPreference(settingsTitle)
                    clickPreference(context.getString(R.string.settings_about))
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.settings_about_declaration))), 10_000))
                    if (!device.hasObject(By.text(channelTitle))) {
                        assertTrue(UiScrollable(UiSelector().scrollable(true)).scrollTextIntoView(channelTitle))
                    }
                    assertFalse(device.hasObject(By.textContains("GitHub token")))
                    toggleChannel(!channel)
                    toggleChannel(channel)
                    if (!device.hasObject(By.text(context.getString(R.string.settings_about_check_for_updates)))) {
                        assertTrue(UiScrollable(UiSelector().scrollable(true)).scrollTextIntoView(context.getString(R.string.settings_about_check_for_updates)))
                    }
                    assertNotNull(device.findObject(By.text(context.getString(R.string.settings_about_check_for_updates))))
                    assertFalse(device.hasObject(By.textContains("GitHub token")))
                } finally {
                    device.waitForIdle()
                    device.takeScreenshot(File(context.cacheDir, "daily-about.png"))
                    device.dumpWindowHierarchy(File(context.cacheDir, "daily-about.xml"))
                }
            }
        } finally {
            Settings.edit(blocking = true) { current ->
                fun <T> restore(pref: PrefDelegate<T>) {
                    if (pref in saved) current[pref] = saved[pref] else current.remove(pref)
                }
                restore(needSignIn)
                restore(updateIntervalDays)
                restore(launchPage)
                restore(recentDownloadLabel)
                restore(useCIUpdateChannel)
                restore(downloadScheme)
                restore(downloadAuthority)
                restore(downloadPath)
                restore(downloadQuery)
                restore(downloadFragment)
            }
            setAppLinkNoticeDismissed(appLinkNoticeDismissed)
        }
    }
}
