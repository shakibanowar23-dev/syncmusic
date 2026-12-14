package com.anowar.syncmusic.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

object Theme {
    val BG = Color.parseColor("#101418")
    val CARD = Color.parseColor("#1C232B")
    val CARD2 = Color.parseColor("#242E38")
    val TEXT = Color.parseColor("#F2F5F7")
    val MUTED = Color.parseColor("#9FB0BE")
    val ACCENT = Color.parseColor("#2FBF71")
    val ACCENT2 = Color.parseColor("#3A86FF")
    val WARN = Color.parseColor("#FFB020")
    val BAD = Color.parseColor("#FF5A5A")
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun cardBg(color: Int, radiusDp: Float = 14f, ctx: Context): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * ctx.resources.displayMetrics.density
    }

fun Context.title(text: String, size: Float = 24f): TextView = TextView(this).apply {
    this.text = text; textSize = size; setTextColor(Theme.TEXT)
    setPadding(0, dp(6), 0, dp(6))
}

fun Context.label(text: String, color: Int = Theme.MUTED, size: Float = 14f): TextView = TextView(this).apply {
    this.text = text; textSize = size; setTextColor(color)
    setPadding(0, dp(4), 0, dp(4))
}

fun Context.bigButton(text: String, color: Int = Theme.ACCENT): Button = Button(this).apply {
    this.text = text; textSize = 17f; setTextColor(Color.WHITE)
    background = cardBg(color, 14f, this@bigButton)
    layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
    ).apply { topMargin = dp(8); bottomMargin = dp(8) }
    isAllCaps = false
}

fun Context.input(hint: String, initial: String = ""): EditText = EditText(this).apply {
    this.hint = hint; setText(initial); textSize = 16f
    setTextColor(Theme.TEXT); setHintTextColor(Theme.MUTED)
    background = cardBg(Theme.CARD2, 12f, this@input)
    setPadding(dp(14), dp(12), dp(14), dp(12))
    layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(6); bottomMargin = dp(6) }
}

fun Context.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = cardBg(Theme.CARD, 16f, this@card)
    setPadding(dp(16), dp(12), dp(16), dp(12))
    layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(8); bottomMargin = dp(8) }
}

fun fmtTime(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

fun View.gone() { visibility = View.GONE }
fun View.visible() { visibility = View.VISIBLE }
