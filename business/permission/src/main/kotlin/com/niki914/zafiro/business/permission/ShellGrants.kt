package com.niki914.zafiro.business.permission

import android.content.ComponentName
import com.niki914.logging.Logger
import android.os.Process

// WHY: shell exit code does not reflect actual system grant state, so every grant must verify via TargetStatus.
internal object ShellGrants {

    suspend fun grant(
        mechanism: GrantMechanism,
        run: suspend (String) -> ShellOutcome?,
        packageName: String,
        accessibilityService: ComponentName?,
        verify: () -> PermissionState,
    ): PermissionState = when (mechanism) {
        GrantMechanism.None -> PermissionState.GRANTED
        is GrantMechanism.Runtime -> grantRuntime(mechanism, run, packageName, verify)
        is GrantMechanism.AppOp -> grantAppOp(mechanism.op, run, packageName, verify)
        GrantMechanism.Accessibility -> grantAccessibility(run, requireNotNull(accessibilityService), verify)
        GrantMechanism.BatteryOptimization -> grantBattery(run, packageName, verify)
    }

    // WHY: OEM ROMs vary in honoring pm grant vs appops set for runtime permissions, so try both.
    private suspend fun grantRuntime(
        mechanism: GrantMechanism.Runtime,
        run: suspend (String) -> ShellOutcome?,
        packageName: String,
        verify: () -> PermissionState,
    ): PermissionState {
        val commands = mechanism.names.map { "pm grant $packageName $it" } +
                mechanism.appOps.map { "appops set $packageName $it allow" }
        var anyAccepted = false
        for (command in commands) {
            val outcome = run(command) ?: continue
            anyAccepted = anyAccepted || outcome.isSuccess
            Logger.d(
                TAG,
                "exec [$command] exit=${outcome.exitCode} stdoutLines=${outcome.stdout.size}"
            )
            if (verify() == PermissionState.GRANTED) return PermissionState.GRANTED
        }
        return if (anyAccepted) PermissionState.DENIED_BY_USER else PermissionState.FAILED
    }

    private suspend fun grantAppOp(
        op: String,
        run: suspend (String) -> ShellOutcome?,
        packageName: String,
        verify: () -> PermissionState,
    ): PermissionState {
        val command = "appops set $packageName $op allow"
        val outcome = run(command)
        Logger.d(
            TAG,
            "exec [$command] exit=${outcome?.exitCode} stdoutLines=${outcome?.stdout?.size}"
        )
        if (verify() == PermissionState.GRANTED) return PermissionState.GRANTED
        return if (outcome?.isSuccess == true) PermissionState.DENIED_BY_USER else PermissionState.FAILED
    }

    private suspend fun grantBattery(
        run: suspend (String) -> ShellOutcome?,
        packageName: String,
        verify: () -> PermissionState,
    ): PermissionState {
        val commands = listOf(
            "dumpsys deviceidle whitelist +$packageName",
            "appops set --uid $packageName RUN_ANY_IN_BACKGROUND allow",
        )
        var anyAccepted = false
        for (command in commands) {
            val outcome = run(command) ?: continue
            anyAccepted = anyAccepted || outcome.isSuccess
            Logger.d(
                TAG,
                "exec [$command] exit=${outcome.exitCode} stdoutLines=${outcome.stdout.size}"
            )
            if (verify() == PermissionState.GRANTED) return PermissionState.GRANTED
        }
        return if (anyAccepted) PermissionState.DENIED_BY_USER else PermissionState.FAILED
    }

    private val settings get() = "settings --user ${Process.myUserHandle().hashCode()}"

    suspend fun enabledServices(run: suspend (String) -> ShellOutcome?): List<String>? {
        val result = run("$settings get secure enabled_accessibility_services") ?: return null
        if (!result.isSuccess) return null
        val value = result.stdout.singleOrNull()?.trim() ?: return null
        if (value.isEmpty() || value == "null") return emptyList()
        return value.split(':').filter(String::isNotEmpty).takeIf { entries ->
            entries.all { ComponentName.unflattenFromString(it) != null }
        }
    }

    // WHY: Android only rebuilds an accessibility connection when the enabled list changes; component-state toggles leave the old binding behind.
    suspend fun reapply(
        run: suspend (String) -> ShellOutcome?,
        service: ComponentName,
        verify: () -> PermissionState,
    ): PermissionState {
        val entries = enabledServices(run) ?: return PermissionState.FAILED
        val others = entries.filterNot { ComponentName.unflattenFromString(it) == service }
        val merged = (others + service.flattenToShortString()).joinToString(":").replace("'", "'\\''")
        val command = if (others.isEmpty()) {
            "$settings delete secure enabled_accessibility_services"
        } else {
            "$settings put secure enabled_accessibility_services '${others.joinToString(":").replace("'", "'\\''")}'"
        }
        val rescan = "$command; sleep 1; $settings put secure enabled_accessibility_services '$merged';" +
                " $settings put secure accessibility_enabled 1"
        if (run(rescan)?.isSuccess != true) return PermissionState.FAILED
        return verify()
    }

    private suspend fun grantAccessibility(
        run: suspend (String) -> ShellOutcome?,
        service: ComponentName,
        verify: () -> PermissionState,
    ): PermissionState {
        val entries = enabledServices(run) ?: return PermissionState.FAILED
        if (entries.none { ComponentName.unflattenFromString(it) == service }) {
            val merged = (entries + service.flattenToShortString()).joinToString(":").replace("'", "'\\''")
            if (run("$settings put secure enabled_accessibility_services '$merged'")?.isSuccess != true) {
                return PermissionState.FAILED
            }
        }
        if (verify() != PermissionState.GRANTED) return PermissionState.DENIED_BY_USER
        if (run("$settings put secure accessibility_enabled 1")?.isSuccess != true) return PermissionState.FAILED
        return verify()
    }

    private const val TAG = "niki914_zafiro_ShellGrants"
}
