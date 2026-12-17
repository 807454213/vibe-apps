package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class InputSafetyTest {
    @Test fun resolvesUnknownOffsetsOnlyWithConsistentAbsoluteSelection() {
        assertEquals(0, InputSafety.offset(-1, 0, 0, 0, 0))
        assertEquals(0, InputSafety.offset(-1, 5, 7, 5, 7))
        assertEquals(6, InputSafety.offset(-1, 4, 4, 10, 10))
        assertNull(InputSafety.offset(-1, 0, 0, -1, -1))
        assertNull(InputSafety.offset(-1, 2, 4, 5, 8))
        assertFalse(InputSafety.complete(8, InputSafety.offset(-1, 4, 4, 10, 10)!!, 4, 4))
    }
    @Test fun directInsertionNeverContainsReturnCharacters() {
        assertEquals("你好🙂 再聊。", InputSafety.insertion("你好🙂\n再聊。"))
        assertFalse(InputSafety.insertion("a\r\nb\tc").any { it == '\n' || it == '\r' || it == '\t' })
    }
    @Test fun rejectsPasswordsAndNonTextEditors() {
        assertTrue(InputSafety.safeType(0x24001))
        assertTrue(InputSafety.safeType(0xa0001))
        for (type in listOf(2, 3, 0x81, 0x91, 0xe1)) assertFalse(InputSafety.safeType(type))
    }
    @Test fun refusesPartialUnknownOrOversizedDrafts() {
        assertTrue(InputSafety.complete(0, 0, 0, 0))
        assertTrue(InputSafety.complete(5, 0, 1, 4))
        assertFalse(InputSafety.complete(5, 1, 0, 0))
        assertFalse(InputSafety.complete(8192, 0, 0, 0))
        assertFalse(InputSafety.complete(5, -1, 0, 0))
        assertFalse(InputSafety.complete(5, 0, -1, -1))
        assertFalse(InputSafety.complete(5, 0, 4, 3))
        assertFalse(InputSafety.complete(5, 0, 5, 5, composing = true))
    }
    @Test fun draftReplacementRequiresExactMatch() {
        assertTrue(InputSafety.unchanged("先保留这段🙂", "先保留这段🙂"))
        assertFalse(InputSafety.unchanged("草稿", "草稿 "))
        assertFalse(InputSafety.unchanged("", "新输入"))
        assertTrue(InputSafety.verified("你好\n再聊", "你好\r\n再聊"))
        assertFalse(InputSafety.verified("你好", "你好你好"))
    }
    @Test fun keyboardPanelLeavesKeyboardAndComposerVisible() {
        val area = KeyboardLayout.area(2670, 134, 1569, 3f, .58f)
        assertEquals(1269, area.bottomOffset)
        assertTrue(2670 - area.bottomOffset < 1569)
        assertTrue(area.maximum < 1401 - 134)
    }
    @Test fun noKeyboardKeepsNormalPanelAndInvalidTransparentBoundsAreIgnored() {
        assertEquals(0, KeyboardLayout.area(2670, 134, null, 3f, .58f).bottomOffset)
        assertNull(KeyboardLayout.area(2670, 134, 134, 3f, .58f).keyboardTop)
        val normal = KeyboardLayout.area(2670, 134, 1569, 3f, .58f)
        val preview = KeyboardLayout.area(2670, 134, 1569, 3f, .92f)
        assertTrue(preview.maximum > normal.maximum)
        assertTrue(preview.maximum < 1569 - 134)
    }
}
