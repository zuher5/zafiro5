package com.niki914.zafiro.mod.feat

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.niki914.zafiro.accessibility.driver.SystemAccessibilityDriver
import com.niki914.zafiro.api.telemetry.Metrics
import com.niki914.zafiro.app.screen.PhonePointer

class ZafiroAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        Metrics.markColdStart("service")
        serviceInfo = serviceInfo?.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        SystemAccessibilityDriver.attach(this)
        PhonePointer.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (SystemAccessibilityDriver.serviceContext !== this) return
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
            type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) {
            val displayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                event.displayId
            } else {
                Display.DEFAULT_DISPLAY
            }
            SystemAccessibilityDriver.recordUiEvent(displayId)
        }
    }

    override fun onInterrupt() {
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (SystemAccessibilityDriver.detach(this)) PhonePointer.detach()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (SystemAccessibilityDriver.detach(this)) PhonePointer.detach()
        super.onDestroy()
    }
}
