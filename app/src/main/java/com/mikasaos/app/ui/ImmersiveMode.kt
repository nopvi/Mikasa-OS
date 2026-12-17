package com.mikasaos.app.ui

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

object ImmersiveMode {

    fun apply(activity: Activity) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.decorView.windowInsetsController
            if (controller != null) {
                hideWithController(controller)
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                window.decorView.setOnApplyWindowInsetsListener { view, insets ->
                    hideWithController(controller)
                    view.onApplyWindowInsets(insets)
                }
            } else {
                compatController(activity).hide(WindowInsetsCompat.Type.systemBars())
                window.decorView.setOnApplyWindowInsetsListener { view, insets ->
                    compatController(activity).hide(WindowInsetsCompat.Type.systemBars())
                    view.onApplyWindowInsets(insets)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    fun reapply(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.window.decorView.windowInsetsController?.let(::hideWithController)
                ?: compatController(activity).hide(WindowInsetsCompat.Type.systemBars())
        } else {
            compatController(activity).hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun compatController(activity: Activity): WindowInsetsControllerCompat =
        @Suppress("DEPRECATION")
        WindowInsetsControllerCompat(activity.window, activity.window.decorView)

    private fun hideWithController(controller: WindowInsetsController) {
        var types = WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            types = types or WindowInsets.Type.systemGestures()
        }
        try {
            controller.hide(types)
        } catch (_: Throwable) {
            controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
        }
    }
}
