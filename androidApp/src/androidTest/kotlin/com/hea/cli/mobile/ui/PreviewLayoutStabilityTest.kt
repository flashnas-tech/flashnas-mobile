package com.hea.cli.mobile.ui

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.client.ClientFileLocation
import com.hea.cli.mobile.client.ClientSpaceKind
import com.hea.cli.mobile.testhost.R
import com.hea.cli.protocol.common.UserIdentity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the shipped viewer, without logging in or writing to a phone gallery. */
@RunWith(AndroidJUnit4::class)
class PreviewLayoutStabilityTest {
    @Test fun photoLocationDoesNotReflow() = checkLayout(1f)
    @Test fun photoLocationDoesNotReflowInLargeType() = checkLayout(1.6f)

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private fun checkLayout(fontScale: Float) {
        val session = AccountSession(AccountRecord(AccountScope(ServerIdentity("fixture"), "111111"),
            UserIdentity("111111", "test")), "fixture", SessionMode.ONLINE)
        val nodes = (1..3).map { FsNode("id$it", null, "IMG_00$it.jpg", AccessPath("photos/$it.jpg"),
            FsNodeKind.FILE, 1024L, "image/jpeg", width = 200, height = 100) }
        val image = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        val state = mutableStateOf(AppModel.State(activeSession = session, previewItems = nodes,
            preview = nodes.first(), previewImageLoading = true))
        val location = mutableStateOf(FileLocationPresentation())
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val where = target.getString(R.string.mobile_location)
        val info = target.getString(R.string.mobile_media_information)
        val zoom = target.getString(R.string.mobile_zoom)
        val loading = target.getString(R.string.mobile_loading_data)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val model = ViewModelProvider(host)[AppModel::class.java]
                host.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(host.resources.displayMetrics.density, fontScale)) {
                        MaterialTheme {
                            Box(Modifier.width(340.dp)) {
                                Preview(state.value, model, more = {}, location = location.value, move = { delta ->
                                    val index = nodes.indexOf(state.value.preview) + delta
                                    location.value = FileLocationPresentation()
                                    state.value = state.value.copy(preview = nodes[index], previewImage = null, previewImageLoading = true)
                                })
                            }
                        }
                    }
                }
            }
            fun inspect(check: (List<SemanticsNode>) -> Unit) {
                val fence = java.util.concurrent.CountDownLatch(1)
                scenario.onActivity { host -> host.window.decorView.postOnAnimation { host.window.decorView.postOnAnimation { fence.countDown() } } }
                assertTrue(fence.await(5, java.util.concurrent.TimeUnit.SECONDS))
                scenario.onActivity { host ->
                    val root = (host.window.decorView as android.view.ViewGroup).descendants.filterIsInstance<RootForTest>().first()
                    root.measureAndLayoutForTest()
                    fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
                    check(flatten(root.semanticsOwner.rootSemanticsNode))
                }
            }
            fun SemanticsNode.matches(text: String) = config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true ||
                config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true
            fun SemanticsNode.rect() = Rect(positionInRoot,
                androidx.compose.ui.geometry.Size(size.width.toFloat(), size.height.toFloat()))
            val controls = listOf(R.string.mobile_preview_info, R.string.mobile_previous, R.string.mobile_next,
                R.string.mobile_original_image, R.string.mobile_preview_save_as, R.string.mobile_share,
                R.string.mobile_preview_more_actions).map(target::getString)
            var photo: Rect? = null
            fun geometry(decoded: Boolean): List<Rect> {
                var bounds = emptyList<Rect>()
                inspect { tree ->
                    assertFalse("Metadata must stay in Details", tree.any { node ->
                        listOf(where, info, zoom, loading).any { node.matches(it) }
                    })
                    bounds = controls.map { text -> tree.first { it.matches(text) }.rect() }
                    assertTrue(bounds.all { it.height > 0 && it.width > 0 })
                    val title = state.value.preview!!.name
                    val picture = tree.singleOrNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(title) == true }
                    val progress = tree.singleOrNull { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) }
                    assertEquals(decoded, picture != null)
                    assertEquals(!decoded, progress != null)
                    if (picture != null) {
                        val rect = picture.rect()
                        assertTrue(rect.top >= bounds[1].bottom && rect.bottom <= bounds.last().top)
                        assertTrue(rect.height > bounds[1].height * 2)
                        if (photo == null) photo = rect else assertEquals(photo, rect)
                    }
                }
                return bounds
            }
            val initial = geometry(decoded = false)
            for ((turn, index) in listOf(0, 1, 2, 1, 0).withIndex()) {
                if (turn > 0) inspect { tree ->
                    val id = if (turn <= 2) R.string.mobile_next else R.string.mobile_previous
                    assertTrue(tree.first { it.matches(target.getString(id)) }.config[SemanticsActions.OnClick].action?.invoke() == true)
                }
                assertEquals(nodes[index], state.value.preview)
                assertEquals(initial, geometry(decoded = false))
                scenario.onActivity { state.value = state.value.copy(previewImage = image, previewImageLoading = false) }
                assertEquals(initial, geometry(decoded = true))
                scenario.onActivity {
                    val segments = if (index == 1) List(10) { "长目录 Album $it" } else listOf("Album")
                    location.value.receipt = AppModel.FileLocationReceipt(nodes[index], session, 1, false,
                        ClientFileLocation(ClientSpaceKind.PERSONAL, "test", segments, "photos", "photos"))
                    location.value.loading = false
                }
                assertEquals(initial, geometry(decoded = true))
            }
            // Exercise the actual sheet in its own Compose window, including the decode transition.
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                scenario.onActivity {
                    location.value = FileLocationPresentation()
                    state.value = state.value.copy(previewImage = null, previewImageLoading = true)
                }
                inspect { tree ->
                    assertTrue(tree.first { it.matches(controls.first()) }.config[SemanticsActions.OnClick].action?.invoke() == true)
                }
                fun sheet(waiting: Boolean, decoded: Boolean): List<Rect> {
                    var previous: List<Rect>? = null
                    repeat(90) {
                        var current: List<Rect>? = null
                        inspect {
                            val roots = android.view.inspector.WindowInspector.getGlobalWindowViews()
                                .filterIsInstance<android.view.ViewGroup>().flatMap { it.descendants.filterIsInstance<RootForTest>().toList() }
                            fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
                            val tree = roots.map { flatten(it.semanticsOwner.rootSemanticsNode) }
                                .firstOrNull { nodes -> nodes.any { it.matches(where) } } ?: return@inspect
                            fun field(text: String) = tree.first { it.matches(text) }
                            val spin = tree.filter { it.matches(loading) }
                            if (spin.size != (if (waiting) 1 else 0)) return@inspect
                            if (waiting) assertTrue(kotlin.math.abs(spin.single().positionInRoot.y - field(where).positionInRoot.y) < field(where).size.height)
                            if (!waiting) assertTrue(tree.any { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> "Album" in text.text } == true })
                            assertEquals(!decoded, field(zoom).config.contains(SemanticsProperties.Disabled))
                            current = listOf(where, info, zoom).map { field(it).rect() }
                        }
                        if (current != null && current == previous) return current!!
                        previous = current
                    }
                    error("Preview details did not settle")
                }
                val pending = sheet(waiting = true, decoded = false)
                scenario.onActivity { state.value = state.value.copy(previewImage = image, previewImageLoading = false) }
                assertEquals(pending, sheet(waiting = true, decoded = true))
                for (segments in listOf(listOf("Album"), List(10) { "长目录 Album $it" })) {
                    scenario.onActivity {
                        location.value.receipt = AppModel.FileLocationReceipt(nodes.first(), session, 1, false,
                            ClientFileLocation(ClientSpaceKind.PERSONAL, "test", segments, "photos", "photos"))
                        location.value.loading = false
                    }
                    assertEquals(pending, sheet(waiting = false, decoded = true))
                }
            }
        }
    }
}
