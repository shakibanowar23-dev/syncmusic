package com.anowar.syncmusic.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Light neumorphism / soft UI (user reference image, 2026-12-14):
 * off-white background, big rounded cards with soft shadows, bold dark
 * headings, colourful gradient tiles with soft coloured glows.
 * No dark overlay/shadow anywhere.
 */
object Theme {
    val BG = Color.parseColor("#EEF1F6")
    val CARD = Color.parseColor("#F8FAFC")
    val CARD2 = Color.parseColor("#E3EAF3")
    val TEXT = Color.parseColor("#17202A")
    val MUTED = Color.parseColor("#5F7186")
    val ACCENT = Color.parseColor("#18B364")   // green
    val ACCENT2 = Color.parseColor("#3A6FF7")  // blue / purple-blue
    val WARN = Color.parseColor("#F08A12")     // orange
    val BAD = Color.parseColor("#E5484D")
    val STROKE = Color.parseColor("#FFFFFF")
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun cardBg(color: Int, radiusDp: Float = 20f, ctx: Context): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * ctx.resources.displayMetrics.density
        if (radiusDp > 0f) setStroke((1 * ctx.resources.displayMetrics.density).toInt(), Theme.STROKE)
    }

/** Gradient tile/button background with a soft coloured glow (shadow colour). */
fun gradientBg(color: Int, radiusDp: Float = 18f, ctx: Context): GradientDrawable {
    val lighter = Color.rgb(
        (Color.red(color) + (255 - Color.red(color)) * 0.35f).toInt(),
        (Color.green(color) + (255 - Color.green(color)) * 0.35f).toInt(),
        (Color.blue(color) + (255 - Color.blue(color)) * 0.35f).toInt()
    )
    return GradientDrawable(
        GradientDrawable.Orientation.TL_BR, intArrayOf(lighter, color)
    ).apply {
        cornerRadius = radiusDp * ctx.resources.displayMetrics.density
    }
}

fun View.colouredGlow(color: Int) {
    elevation = 7f * resources.displayMetrics.density
    outlineAmbientShadowColor = color
    outlineSpotShadowColor = color
}

fun Context.title(text: String, size: Float = 24f): TextView = TextView(this).apply {
    this.text = text; textSize = size; setTextColor(Theme.TEXT)
    typeface = Typeface.DEFAULT_BOLD
    setPadding(0, dp(4), 0, dp(2))
}

fun Context.label(text: String, color: Int = Theme.MUTED, size: Float = 14f): TextView = TextView(this).apply {
    this.text = text; textSize = size; setTextColor(color)
    setPadding(0, dp(4), 0, dp(4))
}

fun Context.bigButton(text: String, color: Int = Theme.ACCENT): Button = Button(this).apply {
    this.text = text; textSize = 17f; setTextColor(Color.WHITE)
    typeface = Typeface.DEFAULT_BOLD
    background = gradientBg(color, 18f, this@bigButton)
    colouredGlow(color)
    layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
    ).apply { topMargin = dp(8); bottomMargin = dp(8) }
    isAllCaps = false
}

fun Context.input(hint: String, initial: String = ""): EditText = EditText(this).apply {
    this.hint = hint; setText(initial); textSize = 16f
    setTextColor(Theme.TEXT); setHintTextColor(Theme.MUTED)
    background = cardBg(Color.WHITE, 16f, this@input)
    elevation = dp(2).toFloat()
    setPadding(dp(14), dp(12), dp(14), dp(12))
    layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(6); bottomMargin = dp(6) }
}

fun Context.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = cardBg(Theme.CARD, 24f, this@card)
    elevation = dp(5).toFloat()
    setPadding(dp(16), dp(14), dp(16), dp(14))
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
