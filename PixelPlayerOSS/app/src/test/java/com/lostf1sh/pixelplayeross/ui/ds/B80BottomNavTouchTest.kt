package com.lostf1sh.pixelplayeross.ui.ds

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.lostf1sh.pixelplayeross.R
import com.lostf1sh.pixelplayeross.presentation.components.chromeBottomInset
import com.lostf1sh.pixelplayeross.ui.glass.B42Renders
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

abstract class B80BottomNavTouchTestBase {
    @get:Rule
    val compose = createComposeRule()

    protected abstract val widthTag: String

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun navItems() = listOf(
        DapNavItem(R.string.tab_home, DapIconKind.Home),
        DapNavItem(R.string.search, DapIconKind.Search),
        DapNavItem(R.string.tab_library, DapIconKind.Library),
    )

    private fun rendersRoot(): File =
        File(System.getenv("B80_RENDERS") ?: "build/test-artifacts/B80-renders").apply { mkdirs() }

    private fun phaseTag(): String {
        val marker = File(rendersRoot(), ".phase")
        return if (marker.isFile) marker.readText().trim().ifEmpty { "after" } else "after"
    }

    private fun saveRender(name: String) {
        val out = File(rendersRoot(), "$name.png")
        val bmp = B42Renders.screen(compose)
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun captureForInset(tag: String, bottomInset: Dp) {
        compose.setContent {
            DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                Box(Modifier.fillMaxSize().background(Dap.page)) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(DapHeights.Nav + bottomInset),
                        color = Color.Transparent,
                    ) {
                        DapBottomNav(
                            items = navItems(),
                            selectedIndex = 0,
                            onSelect = {},
                            contentPadding = PaddingValues(bottom = bottomInset),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        saveRender("navbar-${phaseTag()}-$widthTag-$tag")
    }

    @Test
    fun render_gesture() {
        captureForInset("gesture", chromeBottomInset(24.dp))
    }

    @Test
    fun render_3button() {
        captureForInset("3button", chromeBottomInset(48.dp))
    }

    @Test
    fun tapping_bottom_4dp_selects_each_tab_and_meets_min_touch_target() {
        var inset by androidx.compose.runtime.mutableStateOf(0.dp)
        var selected by mutableIntStateOf(0)
        var densityPxPerDp = 1f
        compose.setContent {
            densityPxPerDp = LocalDensity.current.density
            DapTheme(baseTheme = DapBaseTheme.Graphite, accent = DapAccent.Sage) {
                Box(Modifier.fillMaxSize().background(Dap.page)) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(DapHeights.Nav + inset),
                        color = Color.Transparent,
                    ) {
                        DapBottomNav(
                            items = navItems(),
                            selectedIndex = selected,
                            onSelect = { selected = it },
                            contentPadding = PaddingValues(bottom = inset),
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        val tabMatcher = SemanticsMatcher("Role.Tab") {
            it.config.getOrNull(SemanticsProperties.Role) == Role.Tab
        }
        fun tabBoundsDp(): List<Pair<Float, Float>> =
            compose.onAllNodes(tabMatcher).fetchSemanticsNodes().map {
                val b = it.boundsInRoot
                (b.width / densityPxPerDp) to (b.height / densityPxPerDp)
            }

        compose.waitForIdle()
        val noInsetSizes = tabBoundsDp()

        val expectedLabels = listOf(
            context.getString(R.string.tab_home),
            context.getString(R.string.search),
            context.getString(R.string.tab_library),
        )

        val gestureSizes = mutableListOf<Pair<Float, Float>>()
        val threeButtonSizes = mutableListOf<Pair<Float, Float>>()
        for (rawInset in listOf(24.dp, 48.dp)) {
            val resolved = chromeBottomInset(rawInset)
            inset = resolved
            selected = 0
            compose.waitForIdle()

            val tabs = compose.onAllNodes(tabMatcher)
            tabs.assertCountEquals(3)
            val tabNodes = tabs.fetchSemanticsNodes()
            assertThat(tabNodes.map { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() })
                .isEqualTo(expectedLabels)

            val sizes = tabBoundsDp()
            if (rawInset == 24.dp) gestureSizes += sizes else threeButtonSizes += sizes
            for ((w, h) in sizes) {
                assertThat(w).isAtLeast(48f)
                assertThat(h).isAtLeast(48f)
            }

            val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val tapY = rootBounds.bottom - 2f * densityPxPerDp // inside the last 4 dp from screen bottom edge
            for (idx in listOf(2, 1, 0)) {
                val tapX = tabNodes[idx].boundsInRoot.center.x
                compose.onRoot().performTouchInput {
                    click(Offset(tapX, tapY))
                }
                compose.waitForIdle()
                assertThat(selected).isEqualTo(idx)
            }
        }

        println("TOUCH_HEIGHTS_${widthTag}: noInset=$noInsetSizes gesture=$gestureSizes threeButton=$threeButtonSizes")
        for ((w, _) in noInsetSizes) {
            assertThat(w).isAtLeast(48f)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp-xxhdpi")
class B80BottomNav360Test : B80BottomNavTouchTestBase() {
    override val widthTag: String = "360"
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class B80BottomNav412Test : B80BottomNavTouchTestBase() {
    override val widthTag: String = "412"
}
