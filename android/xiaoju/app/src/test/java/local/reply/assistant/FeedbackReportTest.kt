package local.reply.assistant

import org.junit.Assert.*
import org.junit.Test

class FeedbackReportTest {
    private val diagnostic = DiagnosticSnapshot("1.6.0-beta1", "TestMaker", "TestPhone", 36,
        true, true, true, false, true, 2, true, false, false, false, true)

    @Test fun previewWithoutOptInContainsOnlyUserDescriptionAndCategory() {
        val report = FeedbackReport.build("自动填入", "  输入框没有响应\r\n希望检查  ", null)
        assertEquals("小句反馈\n类型：自动填入\n\n问题描述：\n输入框没有响应\n希望检查", report)
        assertFalse(report.contains("TestMaker")); assertFalse(report.contains("设备与状态"))
    }
    @Test fun optedInDiagnosticUsesWhitelistedStatusFields() {
        val report = FeedbackReport.build("使用问题", "本地测试", diagnostic)
        assertTrue(report.endsWith(diagnostic.text()))
        assertTrue(report.contains("TestMaker TestPhone · Android API 36"))
        assertTrue(report.contains("无障碍开关：true；服务连接：false"))
        assertTrue(report.contains("模型已配置：true；选中应用数量：2"))
        assertFalse(report.contains("API Key")); assertFalse(report.contains("model_id"))
    }
    @Test fun statusDoesNotImplyConnectionFromSystemPermission() {
        val disconnected = diagnostic.text()
        val connected = diagnostic.copy(accessibilityGranted = false, serviceConnected = true).text()
        assertTrue(disconnected.contains("无障碍开关：true；服务连接：false"))
        assertTrue(connected.contains("无障碍开关：false；服务连接：true"))
    }
    @Test fun rejectsEmptyAndUnexpectedCategory() {
        assertThrows(IllegalArgumentException::class.java) { FeedbackReport.build("使用问题", " \n\t", null) }
        assertThrows(IllegalArgumentException::class.java) { FeedbackReport.build("任意\n伪造字段", "描述", null) }
    }
    @Test fun acceptsBoundedUnicodeAndRejectsOversizeAndControls() {
        assertTrue(FeedbackReport.build("功能建议", "字".repeat(1000), null).endsWith("字".repeat(1000)))
        assertTrue(FeedbackReport.build("功能建议", "🙂\n缩进\t文字", null).contains("🙂\n缩进\t文字"))
        assertThrows(IllegalArgumentException::class.java) { FeedbackReport.build("功能建议", "字".repeat(1001), null) }
        assertThrows(IllegalArgumentException::class.java) { FeedbackReport.build("功能建议", "不能\u0000包含控制符", null) }
    }
}
