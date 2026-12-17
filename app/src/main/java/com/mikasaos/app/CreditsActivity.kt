package com.mikasaos.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.mikasaos.app.ui.ImmersiveMode

class CreditsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ImmersiveMode.apply(this)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(resources.getColor(R.color.mikasa_black, null))
            setPadding(dp(18), dp(26), dp(18), dp(36))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(content)

        content.addView(text("Credits & Acknowledgements", 24f, R.color.mikasa_text, true))
        content.addView(text("MikasaOS runs a ParrotOS ARM64 root filesystem on Android.", 13f, R.color.mikasa_muted))
        content.addView(space(22))

        content.addView(section("Base architecture"))
        content.addView(credit(
            "NativOS — orailnoor",
            "Base architecture and inspiration for the chroot, embedded X server, and launcher flow.",
            "https://github.com/orailnoor/NativOS",
        ))
        content.addView(space(16))

        content.addView(section("Operating system"))
        content.addView(credit(
            "Parrot Security / ParrotOS",
            "ParrotOS ARM64 root filesystem, package repositories, and desktop environment.",
            "https://www.parrotsec.org",
        ))
        content.addView(space(16))

        content.addView(section("Display and input"))
        content.addView(credit(
            "Termux:X11 and Xlorie",
            "Embedded X server, native renderer, and Android touch/keyboard translation.",
            "https://github.com/termux/termux-x11",
        ))
        content.addView(credit(
            "Socket redirection hook",
            "Maps filesystem X11 sockets to the embedded server's abstract socket.",
            "https://github.com/orailnoor/NativOS/blob/main/android/socket_hook.c",
        ))
        content.addView(space(16))

        content.addView(section("Android runtime"))
        content.addView(credit(
            "AndroidX, Kotlin, and Kotlin Coroutines",
            "Application framework, lifecycle, and background installation work.",
            "https://developer.android.com",
        ))
        content.addView(space(24))
        content.addView(text("MikasaOS is not affiliated with or endorsed by Parrot Security, Termux, or the NativOS project.", 12f, R.color.mikasa_muted))

        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        ImmersiveMode.reapply(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ImmersiveMode.reapply(this)
    }

    override fun onBackPressed() {
        finish()
    }

    private fun section(title: String): TextView = text(title.uppercase(), 12f, R.color.mikasa_green, true)
        .apply { setPadding(0, dp(4), 0, dp(8)) }

    private fun credit(title: String, detail: String, url: String): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(resources.getColor(R.color.mikasa_surface, null))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener { openUrl(url) }
        }
        card.addView(text(title, 15f, R.color.mikasa_text, true))
        card.addView(text(detail, 12f, R.color.mikasa_muted).apply { setPadding(0, dp(4), 0, dp(4)) })
        card.addView(text(url, 11f, R.color.mikasa_accent).apply { setPadding(0, dp(2), 0, 0) })
        return card
    }

    private fun text(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
    ): TextView = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(resources.getColor(color, null))
        if (bold) setTypeface(null, android.graphics.Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    private fun space(pixels: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(pixels))
    }

    private fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(packageManager) != null) startActivity(intent)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
