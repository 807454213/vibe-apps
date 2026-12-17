package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class QQComposerTest {
    private fun text(pkg: String = "com.tencent.mobileqq", id: String = "com.tencent.mobileqq:id/input",
        widget: String = "android.widget.EditText", raw: String? = null, hint: Boolean = false,
        movement: Int = 0, writable: Boolean = true, textActions: Boolean = false) =
        QQComposer.text(pkg, id, widget, raw, hint, movement, writable, textActions)
    @Test fun acceptsTheObservedNativeEmptyComposerWithoutDependingOnIme() {
        assertEquals("", text())
        assertEquals("", text(raw = ""))
    }
    @Test fun unknownOrNonemptyMetadataMustNotBeAssumedEmpty() {
        assertNull(text(hint = true))
        assertNull(text(movement = 1))
        assertNull(text(writable = false))
        assertNull(text(textActions = true))
    }
    @Test fun theEmptyAdapterOnlyAppliesToTheExactMeasuredQqField() {
        assertNull(text(pkg = "com.example.chat"))
        assertNull(text(id = "com.tencent.mobileqq:id/search"))
        assertNull(text(widget = "android.view.View"))
        assertFalse(QQComposer.isField("com.tencent.mobileqq.fake", "com.tencent.mobileqq:id/input", "android.widget.EditText"))
    }
    @Test fun realDraftsArePreservedIncludingLongMultilineAndCursorAtStartCases() {
        for (draft in listOf("不要覆盖我的草稿", "字".repeat(1000), "第一行\n第二行")) {
            assertEquals(draft, text(raw = draft, textActions = true, movement = 1))
        }
    }
}
