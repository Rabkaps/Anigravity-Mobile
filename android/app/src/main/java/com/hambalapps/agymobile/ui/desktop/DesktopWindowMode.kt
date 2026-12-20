package com.hambalapps.agymobile.ui.desktop

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class WindowLayoutTier {
    COMPACT,
    MEDIUM,
    DESKTOP
}

data class DesktopEnvironmentInfo(
    val isChromeOs: Boolean,
    val isSamsungDex: Boolean,
    val isDesktopUiMode: Boolean,
    val hasFreeformWindowing: Boolean,
    val hasHardwareKeyboard: Boolean,
    val isInMultiWindow: Boolean
) {
    val isDesktopEnvironment: Boolean
        get() = isChromeOs || isSamsungDex || isDesktopUiMode || hasFreeformWindowing
}

@Composable
fun rememberDesktopEnvironmentInfo(): DesktopEnvironmentInfo {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current

    return remember(context, configuration) {
        val pm = context.packageManager
        val isChromeOs = runCatching {
            pm.hasSystemFeature("org.chromium.arc") ||
                pm.hasSystemFeature("org.chromium.arc.device_management") ||
                pm.hasSystemFeature("android.hardware.type.pc")
        }.getOrDefault(false)

        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val isDesktopUiMode = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_DESK ||
            (configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_DESK

        val isSamsungDex = runCatching {
            val field = configuration.javaClass.getField("semDesktopModeEnabled")
            val enabledValue = configuration.javaClass.getField("SEM_DESKTOP_MODE_ENABLED").getInt(null)
            field.getInt(configuration) == enabledValue
        }.getOrDefault(false) || runCatching {
            val field = configuration.javaClass.getField("semDesktopModeEnabled")
            field.getInt(configuration) == 1
        }.getOrDefault(false)

        val hasFreeformWindowing = runCatching {
            pm.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
        }.getOrDefault(false)

        val hasHardwareKeyboard =
            configuration.keyboard == Configuration.KEYBOARD_QWERTY ||
                configuration.keyboard == Configuration.KEYBOARD_12KEY

        val isInMultiWindow = context.findActivity()?.isInMultiWindowMode == true

        DesktopEnvironmentInfo(
            isChromeOs = isChromeOs,
            isSamsungDex = isSamsungDex,
            isDesktopUiMode = isDesktopUiMode,
            hasFreeformWindowing = hasFreeformWindowing,
            hasHardwareKeyboard = hasHardwareKeyboard,
            isInMultiWindow = isInMultiWindow
        )
    }
}

fun resolveWindowLayoutTier(
    maxWidth: Dp,
    env: DesktopEnvironmentInfo,
    preference: String?
): WindowLayoutTier {
    return when (preference?.lowercase()) {
        "mobile" -> WindowLayoutTier.COMPACT
        "desktop" -> when {
            maxWidth >= 700.dp -> WindowLayoutTier.DESKTOP
            maxWidth >= 560.dp -> WindowLayoutTier.MEDIUM
            else -> WindowLayoutTier.COMPACT
        }
        else -> when {
            maxWidth >= 960.dp -> WindowLayoutTier.DESKTOP
            maxWidth >= 840.dp && env.isDesktopEnvironment -> WindowLayoutTier.DESKTOP
            maxWidth >= 600.dp -> WindowLayoutTier.MEDIUM
            else -> WindowLayoutTier.COMPACT
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
