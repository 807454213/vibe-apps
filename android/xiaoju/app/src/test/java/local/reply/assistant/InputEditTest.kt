package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class InputEditTest {
    private val expected = InputEdit(4, 7, "com.tencent.mobileqq", "这是一条测试回复")
    @Test fun acknowledgementDoesNotExpireWhileItsRequestIsCurrent() {
        assertTrue(expected.matches(7, "com.tencent.mobileqq", listOf("这是一条测试回复")))
        val gate = RequestGate()
        val token = gate.begin()!!
        val edit = expected.copy(token = token)
        assertTrue(gate.current(edit.token) && edit.matches(7, edit.pkg, listOf(edit.text)))
        gate.cancel()
        gate.begin()
        assertFalse(gate.current(edit.token))
    }
    @Test fun changedPartialOrUnknownUserTextIsNeverAcknowledgedAsOurWrite() {
        for (texts in listOf(emptyList(), listOf("这是一条"), listOf("这是另一条测试回复"),
                listOf("这是一条测试回复", "另一段"), listOf(""))) {
            assertFalse(expected.matches(7, expected.pkg, texts))
        }
    }
    @Test fun otherWindowsOrPackagesCannotAcknowledgeOurWrite() {
        assertFalse(expected.matches(8, expected.pkg, listOf(expected.text)))
        assertFalse(expected.matches(7, "com.tencent.mm", listOf(expected.text)))
        assertFalse(expected.matches(7, null, listOf(expected.text)))
    }
}
