package com.mikasaos.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max

class TerminalLogView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ScrollView(context, attrs) {

    enum class Kind { COMMAND, INFO, DETAIL, SUCCESS, WARNING, ERROR }

    private val output = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTypeface(Typeface.MONOSPACE)
        setTextIsSelectable(true)
        setPadding(dp(12), dp(10), dp(12), dp(16))
        setTextColor(Color.rgb(216, 226, 240))
    }

    private var followOutput = true
    private val maxChars = 120_000

    init {
        setBackgroundColor(Color.rgb(7, 10, 16))
        addView(output, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            val child = getChildAt(0) ?: return@setOnScrollChangeListener
            followOutput = scrollY + height >= child.height - dp(8) || scrollY < oldScrollY
        }
    }

    fun append(message: String, kind: Kind = Kind.INFO) {
        val line = when (kind) {
            Kind.COMMAND -> "$ $message"
            else -> message
        }
        val spans = SpannableString("$line\n")
        val color = when (kind) {
            Kind.COMMAND -> Color.rgb(108, 139, 255)
            Kind.INFO -> Color.rgb(216, 226, 240)
            Kind.DETAIL -> Color.rgb(138, 148, 168)
            Kind.SUCCESS -> Color.rgb(74, 222, 128)
            Kind.WARNING -> Color.rgb(251, 191, 36)
            Kind.ERROR -> Color.rgb(255, 92, 114)
        }
        spans.setSpan(ForegroundColorSpan(color), 0, spans.length, 0)
        if (kind == Kind.ERROR) {
            spans.setSpan(BackgroundColorSpan(Color.rgb(64, 14, 24)), 0, spans.length, 0)
            spans.setSpan(StyleSpan(Typeface.BOLD), 0, spans.length, 0)
        }
        output.append(spans)
        trimIfNeeded()
        if (followOutput) post { fullScroll(View.FOCUS_DOWN) }
    }

    fun appendLines(text: String, kind: Kind = Kind.DETAIL) {
        text.lines().forEach { line ->
            if (line.isNotBlank()) append(line.trimEnd(), kind)
        }
    }

    fun clear() {
        output.text = ""
        followOutput = true
    }

    private fun trimIfNeeded() {
        val text = output.text ?: return
        if (text.length <= maxChars) return
        val cut = max(0, text.length - maxChars)
        var start = text.indexOf('\n', cut)
        if (start < 0) start = cut
        output.text = text.subSequence(start.coerceAtMost(text.length), text.length)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
