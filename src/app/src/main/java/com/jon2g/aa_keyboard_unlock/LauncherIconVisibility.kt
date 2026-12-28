package com.jon2g.aa_keyboard_unlock

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/** Shows or hides the app icon in the launcher by enabling/disabling [LauncherActivityAlias] only. */
object LauncherIconVisibility {
    private const val LAUNCHER_ALIAS_CLASS = ".LauncherActivityAlias"

    fun isHidden(context: Context): Boolean {
        val component = launcherComponent(context)
        return context.packageManager.getComponentEnabledSetting(component) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    fun apply(context: Context, hideLauncherIcon: Boolean) {
        val component = launcherComponent(context)
        val newState = if (hideLauncherIcon) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        val pm = context.packageManager
        if (pm.getComponentEnabledSetting(component) != newState) {
            pm.setComponentEnabledSetting(
                component,
                newState,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    private fun launcherComponent(context: Context): ComponentName =
        ComponentName(context.packageName, "${context.packageName}$LAUNCHER_ALIAS_CLASS")
}