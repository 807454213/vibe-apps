package local.reply.assistant

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.os.PowerManager
import android.view.accessibility.AccessibilityWindowInfo

/** A focusable assistant editor may own focus while its original chat remains underneath. */
object ChatWindowScope {
    fun presented(service: AccessibilityService, id: Int, pkg: String): Boolean {
        if (!service.getSystemService(PowerManager::class.java).isInteractive || service.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false
        val windows = service.windows
        val keyboards = windows.filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }.mapNotNull { it.root?.packageName?.toString() }.toSet()
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() !in keyboards }
        val foreground = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive }
        if (foreground != null && foreground.id != id) return false
        return apps.any { it.id == id && it.root?.packageName?.toString() == pkg }
    }
}
