package local.reply.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantReadinessTest {
    @Test fun enabledSystemSwitchDoesNotMeanTheServiceIsConnected() {
        assertEquals(AssistantReadiness.DISCONNECTED, state(connected = false))
        assertEquals("检查服务连接", state(connected = false).primary)
    }
    @Test fun missingConsentNeverReportsReady() {
        assertEquals(AssistantReadiness.CONSENT, state(consent = false))
        assertEquals("了解并启用", state(consent = false).primary)
    }
    @Test fun nextStepResolvesTheFirstMissingRequirement() {
        assertEquals(AssistantReadiness.PAUSED, state(enabled = false, consent = false, permission = false))
        assertEquals(AssistantReadiness.CONSENT, state(consent = false, permission = false))
        assertEquals(AssistantReadiness.PERMISSION, state(permission = false, connected = false, configured = false))
        assertEquals(AssistantReadiness.DISCONNECTED, state(connected = false, configured = false))
        assertEquals(AssistantReadiness.MODEL, state(configured = false, hasApps = false))
        assertEquals(AssistantReadiness.APPS, state(hasApps = false))
    }
    @Test fun missingSetupLeadsToTheMatchingAction() {
        assertEquals("开启无障碍服务", state(permission = false).primary)
        assertEquals("配置模型", state(configured = false).primary)
        assertEquals("选择聊天应用", state(hasApps = false).primary)
    }
    @Test fun completeSetupOpensChatAndPausingTakesPrecedence() {
        assertEquals(AssistantReadiness.READY, state())
        assertEquals("打开聊天应用", state().primary)
        assertEquals(AssistantReadiness.PAUSED, state(enabled = false))
    }
    private fun state(enabled: Boolean = true, consent: Boolean = true, permission: Boolean = true,
        connected: Boolean = true, configured: Boolean = true, hasApps: Boolean = true) =
        AssistantReadiness.evaluate(enabled, consent, permission, connected, configured, hasApps)
}
