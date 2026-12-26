package com.guzifeng.oppowrite

import android.view.View
import android.widget.LinearLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.guzifeng.oppowrite.ui.ReaderWorkspace
import com.guzifeng.oppowrite.ui.px
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the same hierarchy across window changes without opening the user's library. */
@RunWith(AndroidJUnit4::class)
class ReaderWorkspaceTest {
    @Test fun portraitDrawerDoesNotReflowTheDocument() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        instrument.runOnMainSync {
            val workspace = ReaderWorkspace(context, View(context), View(context), LinearLayout(context), {}, {})
            workspace.setReadingActions({}, {})
            fun resize(width: Int, height: Int) {
                val w = context.px(width)
                val h = context.px(height)
                workspace.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                workspace.layout(0, 0, w, h)
            }

            resize(1280, 900)
            assertTrue(workspace.docked)
            assertTrue(workspace.navigation.right < workspace.viewport.left)
            assertTrue(workspace.viewport.right < workspace.inspector.left)
            val landscape = workspace.viewport.width

            resize(840, 1200)
            val portrait = workspace.viewport.width
            assertFalse(workspace.drawerOpen)
            assertTrue(portrait > context.px(800))
            workspace.showInspector()
            resize(840, 1200)
            assertTrue(workspace.drawerOpen)
            assertEquals(portrait, workspace.viewport.width)
            assertTrue(workspace.inspector.left < workspace.viewport.right)

            resize(1280, 900)
            assertFalse(workspace.drawerOpen)
            assertEquals(landscape, workspace.viewport.width)
        }
    }
}
