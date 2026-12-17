package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class ReplyCoreTest {
    private val valid = """{"replies":[{"topic":"周末放空","text":"给周末放个轻松假。"},{"topic":"放慢节奏","text":"找个安静的地方走走吧。"},{"topic":"聊聊去处","text":"你想去公园还是河边？"}]}"""
    @Test fun preservesThreeModelChosenTopicsInTheirOriginalOrder() {
        val replies = ReplyCodec.parse(valid)
        assertEquals(listOf("周末放空", "放慢节奏", "聊聊去处"), replies.map { it.topic })
        assertEquals(3, replies.map { it.text }.toSet().size)
    }
    @Test fun acceptsOneJsonFenceButNotProse() {
        assertEquals(3, ReplyCodec.parse("```json\n$valid\n```").size)
        fails(FailureKind.FORMAT) { ReplyCodec.parse("这里是回复：$valid") }
    }
    @Test fun rejectsWrongCountDuplicateTopicAndDuplicateReply() {
        fails(FailureKind.FORMAT) { ReplyCodec.parse("""{"replies":[]}""") }
        fails(FailureKind.FORMAT) { ReplyCodec.parse(valid.replace("周末放空", "放慢节奏")) }
        fails(FailureKind.FORMAT) { ReplyCodec.parse(valid.replace("给周末放个轻松假。", "找个安静的地方走走吧。")) }
    }
    @Test fun topicsCanChangeWithWorkContextButMustBeValid() {
        val work = valid.replace("周末放空", "确认岗位职责").replace("放慢节奏", "了解工作安排").replace("聊聊去处", "询问面试流程")
        assertEquals("确认岗位职责", ReplyCodec.parse(work).first().topic)
        fails(FailureKind.FORMAT) { ReplyCodec.parse(valid.replace("周末放空", " ")) }
        fails(FailureKind.FORMAT) { ReplyCodec.parse(valid.replace("周末放空", "长".repeat(25))) }
        fails(FailureKind.FORMAT) { ReplyCodec.parse(valid.replace("周末放空", "\\u0000")) }
    }
    @Test fun rejectsBlankOverlongAndControlCharacters() {
        fails(FailureKind.FORMAT) { ReplyCodec.parse(valid.replace("给周末放个轻松假。", " ")) }
        fails(FailureKind.FORMAT) { ReplyCodec.parse(valid.replace("给周末放个轻松假。", "长".repeat(281))) }
        fails(FailureKind.FORMAT) { ReplyCodec.parse(valid.replace("给周末放个轻松假。", "\\u0000")) }
    }
    @Test fun insufficientContextIsActionable() { fails(FailureKind.CONTEXT) { ReplyCodec.parse("""{"needs_more_context":true}""") } }
    @Test fun gatePreventsDoubleRequestsAndIgnoresCanceledCallbacks() {
        val gate = RequestGate()
        val first = gate.begin()!!
        assertNull(gate.begin())
        gate.cancel()
        val second = gate.begin()!!
        assertFalse(gate.current(first)); assertFalse(gate.finish(first)); assertTrue(gate.current(second))
        assertTrue(gate.finish(second)); assertFalse(gate.busy()); assertFalse(gate.finish(second))
    }
    @Test fun modelCredentialsRejectNewlinesAndInvalidIds() {
        assertTrue(ModelConfig("test-key", "ep-test-123").valid())
        assertFalse(ModelConfig("test\nkey", "ep-test").valid())
        assertFalse(ModelConfig("test", "model with spaces").valid())
        assertFalse(ModelConfig("", "model").valid())
    }
    private fun fails(kind: FailureKind, action: () -> Unit) {
        try { action(); fail("Expected $kind") } catch (failure: ReplyFailure) { assertEquals(kind, failure.kind) }
    }
}
