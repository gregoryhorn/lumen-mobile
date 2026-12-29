package dev.gregory.lumenlive

import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern
import java.net.URL
import org.json.JSONObject

/** Requires a clean debug TV app and the local fixture, reached via emulator or an explicit ADB reverse. */
@RunWith(AndroidJUnit4::class)
class FixturePortalTvTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = instrumentation.targetContext.packageName

    @Test
    fun deniedThenValidLogin_rendersMovingVideo_andBackRestoresNativeFocus() {
        assertTrue("Never run the fixture against a viewer's installed account", app.endsWith(".fixture"))
        val arguments = InstrumentationRegistry.getArguments()
        val host = when (arguments.getString("fixtureTransport")) {
            "adb-reverse" -> "127.0.0.1"
            null -> {
                assertTrue("Physical tests must explicitly select loopback ADB reverse", Build.HARDWARE in setOf("ranchu", "goldfish"))
                "10.0.2.2"
            }
            else -> error("Unknown fixture transport")
        }
        val port = arguments.getString("fixturePort")?.toInt() ?: 8765
        require(port in 1..65535)
        fun counts(): JSONObject = JSONObject(URL("http://$host:$port/fixture-state").readText())
        withTvActivity { scenario ->
            waitForLabel("Portal URL", "Portal URL on the clean fixture install")
            enter("Portal URL", "http://$host:$port")
            enter("Username", "viewer")
            enter("Password", "wrong")
            selectConnect()
            waitForLabel("The portal did not authorize this account. Check its login or subscription.", "a visible account rejection")
            assertNull("Denied login must not reach the guide", findLabel(LIVE_GUIDE))

            enter("Password", "demo")
            selectConnect()
            // Snapshot at the first Live EPG request. UI traversal on a slow emulator can
            // outlast the idle delay, after which library indexing requests both catalogues.
            val startup = await("initial Live programme requests") {
                counts().takeIf { it.optInt("api.epg") > 0 }
            }
            assertEquals(1, startup.getInt("auth.denied"))
            assertEquals(1, startup.getInt("auth.accepted"))
            assertEquals(0, startup.optInt("api.movies.categories"))
            assertEquals(0, startup.optInt("api.series.categories"))
            waitForLabel("CATEGORIES")
            waitForLabel("Tune Channel 101")
            assertNull("The EPG is closed at launch", findLabel(LIVE_GUIDE))
            await("native launch focus on Channel 101") {
                device.findObject(By.pkg(app).res("channel:101"))?.takeIf(::hasNativeFocus)
            }
            assertNull("Phone's non-English category rule applies", findLabel("Category FR| Fixture Hidden"))
            waitForLabel("Fixture Now 101", "current programme inline in the channel list")
            assertEquals(0, counts().optInt("api.streams.2"))
            activate("live-category:2")
            await("second category and full channel name") { findLabel(Pattern.compile("Tune Channel 111.*end to end")) }
            activate("live-category:1")
            waitForLabel("Tune Channel 101")
            assertEquals(1, counts().optInt("api.streams.1"))
            assertEquals(1, counts().optInt("api.streams.2"))
            assertEquals(0, counts().optInt("api.streams.3"))
            assertEquals(0, counts().optInt("api.streams.unscoped"))

            activate("Find live channels")
            await("visible native Android TV keyboard") {
                var visible = false
                scenario.onActivity { visible = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
                true.takeIf { visible }
            }
            val search = await("focused channel search editor") {
                device.findObject(By.pkg(app).res("Channel name").clazz(EDIT_TEXT))?.takeIf { it.isFocused }
            }
            search.text = "102"
            device.pressBack()
            activate("Find channels")
            await("submitted channel search") { findLabel(Pattern.compile(".*Search: 102")) }
            waitForLabel("Tune Channel 102")
            assertNull("Search scoped to group and query", findLabel("Tune Channel 101"))
            activate("Clear live search")
            waitForLabel("Tune Channel 101")

            activate("Open programme guide")
            await("Live guide") { findLabel(LIVE_GUIDE) }
            waitForLabel("Tune Channel 101")
            await("a readable current programme for Channel 101") {
                findLabel(Pattern.compile(".*Fixture Now 101.*"))
            }
            val initial = await("native focus on the first channel or its current programme") {
                focusedKey(CHANNEL_101_FOCUS)
            }
            if (initial.endsWith("channel:101")) {
                assertTrue("D-pad Right from Channel 101 into its current programme", device.pressDPadRight())
            }
            val origin = await("native focus on the Channel 101 programme") { focusedKey(SHOW_101_FOCUS) }

            assertNull("Merely focusing the guide must not be playback", findLabel("Playing Channel 101"))
            assertTrue("Select on the focused guide item", device.pressDPadCenter())
            waitForLabel("Playing Channel 101")
            verifyMovingFixturePixels()
            assertTrue("Channel Up from the MPEG-TS channel", device.pressKeyCode(KeyEvent.KEYCODE_CHANNEL_UP))
            waitForLabel("Playing Channel 102", "first decoded HLS frame on Channel 102")

            assertTrue("Back from playback", device.pressBack())
            await("Live guide") { findLabel(LIVE_GUIDE) }
            await("native focus restored to $origin") {
                device.findObject(By.pkg(app).res(origin))?.takeIf(::hasNativeFocus)
            }
            assertNull("First-frame playback status must be gone after Back", findLabel("Playing Channel 102"))
            device.pressBack()
            await("Back closes the guide and returns to browsing") {
                findLabel("CATEGORIES")?.takeIf { findLabel(LIVE_GUIDE) == null }
            }
            activate("Movies")
            activate("demand-category:shelf:Watchlist")
            waitForLabel("Link your account in Settings → Trakt")
            assertNull(device.findObject(By.pkg(app).res("Trakt trending and watchlist")))
            activate("demand-category:all")
            activate("demand-title:201")
            waitForTitleDescription("A silent color study in motion.")
            activate("detail-close")
            await("native focus restored to the movie poster before using the toolbar") {
                device.findObject(By.pkg(app).res("demand-title:201"))?.takeIf(::hasNativeFocus)
            }
            assertTrue("Up from the poster grid to the toolbar", device.pressDPadUp())
            // Accessibility activation of Movies did not move native focus off Live TV.
            for (id in listOf("Live TV", "Movies", "Series", "Find Movies", "Filter Movies")) {
                await("native toolbar focus on $id") {
                    device.findObject(By.pkg(app).res(id))?.takeIf(::hasNativeFocus)
                }
                if (id != "Filter Movies") assertTrue("Right from $id", device.pressDPadRight())
            }
            assertTrue("Open movie filters", device.pressDPadCenter())
            activate("title-filter-genre")
            activate("genre-Adventure")
            await("Adventure as the active genre filter") {
                device.findObject(By.pkg(app).res("title-filter-genre"))?.takeIf {
                    it.contentDescription?.contains("Genre: Adventure") == true || it.text == "Genre: Adventure" ||
                        it.hasObject(By.text("Genre: Adventure"))
                }
            }
            activate("title-filter-year")
            activate("year-2025")
            waitForLabel("Year: 2025")
            activate("title-filter-rating")
            waitForLabel("Rating 7+: On")
            activate("title-filter-newest")
            waitForLabel("Newest first: On")
            activate("title-filter-apply")
            activate("demand-title:201")
            waitForTitleDescription("A silent color study in motion.")
            assertEquals(1, counts().optInt("api.movies.details"))
            activate("detail-play")
            verifyMovingFixturePixels()
            assertTrue("Movie content was requested", counts().optInt("media.movie") > 0)
            assertTrue("Back from the movie", device.pressBack())
            val wide = android.graphics.Bitmap.createBitmap(480, 270, android.graphics.Bitmap.Config.ARGB_8888)
            wide.eraseColor(android.graphics.Color.MAGENTA)
            val encoded = java.io.ByteArrayOutputStream()
            wide.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, encoded)
            wide.recycle()
            kotlinx.coroutines.runBlocking {
                dev.gregory.lumenlive.metadata.TitleMetadataCache(instrumentation.targetContext).writePoster(
                    dev.gregory.lumenlive.xtream.Account(dev.gregory.lumenlive.xtream.Portal.parse("http://$host:$port", true), "viewer", "demo"),
                    dev.gregory.lumenlive.xtream.DemandKind.Series, "301", encoded.toByteArray())
            }
            activate("Series")
            activate("demand-category:shelf:Calendar")
            waitForLabel("Link your account in Settings → Trakt")
            activate("demand-category:all")
            val bounds = await("landscape fixture artwork displayed") {
                val rect = device.findObject(By.pkg(app).res("demand-title:301"))?.visibleBounds ?: return@await null
                val frame = instrumentation.uiAutomation.takeScreenshot() ?: return@await null
                val pixel = frame.getPixel(rect.centerX(), rect.centerY())
                frame.recycle()
                rect.takeIf { android.graphics.Color.red(pixel) > 225 && android.graphics.Color.blue(pixel) > 225 && android.graphics.Color.green(pixel) < 30 }
            }
            assertEquals("Portrait frame for landscape art: $bounds", 0.6, bounds.width().toDouble() / bounds.height(), 0.025)
            activate("demand-title:301")
            waitForTitleDescription("A series of silent movement studies.")
            activate("detail-play")
            waitForLabel("S1 E1, Fixture Episode")
            device.pressBack()
            await("Back closes episodes and restores the series title") {
                device.findObject(By.pkg(app).res("demand-title:301"))?.takeIf(::hasNativeFocus)
            }
            activate("demand-title:301")
            waitForTitleDescription("A series of silent movement studies.")
            activate("detail-play")
            activate("demand-episode:401")
            await("Series requested episode video") { true.takeIf { counts().optInt("media.episode") > 0 } }
            waitForLabel("Playing Fixture Episode", "the first decoded Episode frame")
            verifyMovingFixturePixels()
            assertTrue("Back from the episode", device.pressBack())
            assertEquals(1, counts().optInt("api.series.episodes"))
            assertEquals(0, counts().optInt("api.movies.unscoped"))
            assertEquals(0, counts().optInt("api.series.unscoped"))
            activate("App settings")
            waitForLabel("Privacy & playback")
            waitForLabel("Playback connection")
            device.pressBack()
            await("Back dismisses settings without editing the account") {
                true.takeIf { findLabel("Privacy & playback") == null }
            }
            scenario.recreate()
            activate("Movies")
            activate("demand-title:201")
            waitForTitleDescription("A silent color study in motion.")
            assertEquals(1, counts().optInt("api.movies.details"))
        }
    }

    private fun withTvActivity(block: (ActivityScenario<MainActivity>) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                block(scenario)
            } finally {
                // ActivityScenario.close waits for an idle main queue before finishing.
                // Continuous TV motion can keep that queue busy on software renderers.
                instrumentation.runOnMainSync {
                    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<MainActivity>().forEach { it.finish() }
                }
            }
        }
    }

    private fun enter(label: String, value: String) {
        for (step in 0 until 4) {
            if (device.findObject(By.pkg(app).res(label).clazz(EDIT_TEXT))?.isFocused == true) break
            assertTrue("D-pad to $label", if (label == "Password" && focusedConnect() != null) device.pressDPadUp() else device.pressDPadDown())
        }
        val editor = await("accessible $label editor") {
            device.findObject(By.pkg(app).res(label).clazz(EDIT_TEXT))?.takeIf { it.isFocused }
        }
        // Enter fixture data through the editor action after native focus arrives.
        editor.text = value
    }

    private fun selectConnect() {
        await("enabled Connect button") { device.findObject(By.pkg(app).res("Connect"))?.takeIf { it.isEnabled } }
        // Starting at Portal URL or Password, Down must traverse the TV form to Connect.
        for (step in 0 until 4) {
            if (focusedConnect() != null) break
            assertTrue("D-pad Down through Connect form", device.pressDPadDown())
        }
        await("native focus on Connect", poll = ::focusedConnect)
        assertTrue("Select on Connect", device.pressDPadCenter())
    }

    private fun focusedConnect(): UiObject2? = device.findObject(By.pkg(app).res("Connect"))?.takeIf(::hasNativeFocus)

    private fun hasNativeFocus(node: UiObject2): Boolean =
        node.isFocused || node.hasObject(By.focused(true))

    private fun focusedKey(selector: Pattern): String? =
        device.findObjects(By.pkg(app).res(selector)).firstNotNullOfOrNull { node ->
            node.resourceName?.takeIf { hasNativeFocus(node) }
        }

    private fun findLabel(label: String): UiObject2? = findLabel(Pattern.compile(Pattern.quote(label)))

    private fun findLabel(label: Pattern): UiObject2? =
        device.findObject(By.pkg(app).desc(label)) ?: device.findObject(By.pkg(app).text(label))

    private fun waitForLabel(label: String, description: String = label): UiObject2 =
        await(description) { findLabel(label) }

    private fun waitForTitleDescription(expected: String) {
        fun containsDescription(node: AccessibilityNodeInfo): Boolean {
            if (node.viewIdResourceName?.substringAfterLast('/') == "title-description" &&
                node.isVisibleToUser && expected == node.text?.toString()) return true
            for (index in 0 until node.childCount) {
                if (node.getChild(index)?.let(::containsDescription) == true) return true
            }
            return false
        }
        await("visible movie or series description: $expected") {
            true.takeIf { instrumentation.uiAutomation.rootInActiveWindow?.let(::containsDescription) == true }
        }
    }

    // Framework items expose an accessibility click, not a simulated touchscreen gesture.
    private fun activate(id: String) {
        fun visit(node: AccessibilityNodeInfo): Boolean {
            if (node.packageName?.toString() == app && node.viewIdResourceName?.substringAfterLast('/') == id &&
                node.isEnabled && node.isVisibleToUser) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                if (visit(child)) return true
            }
            return false
        }
        await("accessible activation for $id") {
            true.takeIf { instrumentation.uiAutomation.rootInActiveWindow?.let(::visit) == true }
        }
    }

    private fun verifyMovingFixturePixels() {
        // A real full-display capture includes the SurfaceView. Only count direct orange↔blue
        // changes inside the video, not status or chrome animations around its edges.
        val first = await("visible decoded video stripes", timeoutMs = 3_000L) {
            sampleFrame()?.takeIf { frame -> frame.count { it == ORANGE } >= 10 && frame.count { it == BLUE } >= 10 }
        }
        await("moving Channel 101 stripes across decoded frames") {
            sampleFrame()?.takeIf { next ->
                first.indices.count { index -> first[index] != EMPTY && next[index] != EMPTY && first[index] != next[index] } >= 10
            }
        }
    }

    private fun sampleFrame(): IntArray? {
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return null
        try {
            return IntArray(24 * 9) { index ->
                val x = bitmap.width * (24 + (index % 24) * 2) / 96
                val y = bitmap.height * (36 + (index / 24) * 3) / 96
                val px = bitmap.getPixel(x, y)
                val red = Color.red(px)
                val green = Color.green(px)
                val blue = Color.blue(px)
                when {
                    red >= 150 && green in 60..190 && blue < 90 && red - green > 35 && green - blue > 25 -> ORANGE
                    green in 35..145 && red < 90 && blue - red > 55 && blue - green > 40 -> BLUE
                    else -> EMPTY
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun <T : Any> await(description: String, timeoutMs: Long = TIMEOUT_MS, poll: () -> T?): T {
        val end = SystemClock.uptimeMillis() + timeoutMs
        do {
            try {
                // API 36 can retain the pre-login Compose subtree after the live region changes.
                if (Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
                poll()?.let { return it }
            } catch (_: StaleObjectException) {
                // Compose may replace a virtual node between locating and reading it.
            }
            SystemClock.sleep(125)
        } while (SystemClock.uptimeMillis() < end)
        throw AssertionError("Timed out waiting for $description")
    }

    private companion object {
        const val EDIT_TEXT = "android.widget.EditText"
        const val TIMEOUT_MS = 20_000L
        const val EMPTY = 0
        const val ORANGE = 1
        const val BLUE = 2
        val LIVE_GUIDE = Pattern.compile("Live guide", Pattern.CASE_INSENSITIVE)
        val CHANNEL_101_FOCUS = Pattern.compile("(?:[^/]+/)?(?:channel:101|show:101:[0-9]+)")
        val SHOW_101_FOCUS = Pattern.compile("(?:[^/]+/)?show:101:[0-9]+")
    }
}
