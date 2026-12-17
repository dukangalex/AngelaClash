package io.chainbox.clash

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** One of the twelve zodiac dark themes. Muted, gentle, dark only. */
data class ZodiacTheme(
    val key: String,
    val name: String,      // 生肖
    val colorName: String, // 代表色名
    val desc: String,
    val bg: Color,
    val accent: Color,
    val accent2: Color,
) {
    val bg0: Color get() = mix(bg, Color.Black, 0.38f)
    val bg2: Color get() = mix(mix(bg, Color.White, 0.10f), accent, 0.16f)
    val surface: Color get() = mix(bg, Color.White, 0.075f)
    val surface2: Color get() = mix(bg, Color.White, 0.125f)
    val glass: Color get() = mix(bg, Color.White, 0.09f).copy(alpha = 0.82f)
    val text: Color get() = mix(Color(0xFFF4F1EA), accent, 0.10f)
    val dim: Color get() = mix(text, bg, 0.42f)
    val accentSoft: Color get() = accent.copy(alpha = 0.17f)
    val selBg: Color get() = mix(surface, accent, 0.14f)
    val onAccent: Color get() = mix(bg, Color.Black, 0.55f)
}

fun mix(a: Color, b: Color, t: Float): Color = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = a.alpha + (b.alpha - a.alpha) * t,
)

private fun c(hex: Long) = Color(hex)

val ZodiacThemes: List<ZodiacTheme> = listOf(
    ZodiacTheme("rat", "鼠", "雾蓝", "清晨雾气里的蓝灰，安静克制", c(0xFF0E1218), c(0xFF93A9C0), c(0xFF7E97B2)),
    ZodiacTheme("ox", "牛", "泥灰", "大地色的灰，沉稳耐看", c(0xFF131110), c(0xFFB3A189), c(0xFF9D8B72)),
    ZodiacTheme("tiger", "虎", "锈橙", "压暗的锈色，暖而不燥", c(0xFF161009), c(0xFFC08D64), c(0xFFAB7A55)),
    ZodiacTheme("rabbit", "兔", "雾粉", "蒙了灰的粉，柔和不甜", c(0xFF150F12), c(0xFFC6A3AB), c(0xFFB08D97)),
    ZodiacTheme("dragon", "龙", "青灰", "深水青灰，清凉收敛", c(0xFF0C1413), c(0xFF84ACA2), c(0xFF6F978C)),
    ZodiacTheme("snake", "蛇", "苔绿", "苔藓的绿，低调温润", c(0xFF10140D), c(0xFF9DB088), c(0xFF879A72)),
    ZodiacTheme("horse", "马", "暖陶", "陶土的暖", c(0xFF17100C), c(0xFFC6916F), c(0xFFB07E5E)),
    ZodiacTheme("goat", "羊", "米灰", "米汤一样的灰，温吞柔和", c(0xFF14120E), c(0xFFBFB096), c(0xFFA89A7E)),
    ZodiacTheme("monkey", "猴", "橄榄", "橄榄灰绿，活泼但压得住", c(0xFF12130C), c(0xFFA8AB84), c(0xFF92956E)),
    ZodiacTheme("rooster", "鸡", "麦黄", "麦穗的黄，暖得克制", c(0xFF151106), c(0xFFCBB27C), c(0xFFB59C66)),
    ZodiacTheme("dog", "狗", "暖咖", "咖啡的暖棕，踏实亲近", c(0xFF140F0D), c(0xFFB08F74), c(0xFF9A7C62)),
    ZodiacTheme("pig", "猪", "藕荷", "藕荷紫灰，淡雅安稳", c(0xFF121017), c(0xFFABA0BA), c(0xFF9589A6)),
)

/** Default theme per user decision 2026-12-16: 猴 · 橄榄. */
val DefaultTheme: ZodiacTheme = ZodiacThemes.first { it.key == "monkey" }

val LocalTheme = staticCompositionLocalOf { DefaultTheme }
