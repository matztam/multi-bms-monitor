package io.github.matztam.multibmsmonitor

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

fun num(v: Float, digits: Int, locale: Locale = Locale.getDefault()): String {
    val s = String.format(locale, "%.${digits}f", v)
    // No "-0.0" caused by rounding.
    return if (s.startsWith("-") && s.none { it in '1'..'9' }) s.drop(1) else s.replace('-', '\u2212')
}

fun amps(a: Float, locale: Locale = Locale.getDefault()) =
    num(a, if (abs(a) < 9.995f) 2 else if (abs(a) < 99.95f) 1 else 0, locale)

@Composable
fun duration(hours: Float): String {
    val min = (hours * 60).roundToInt()
    return when {
        min < 60 -> stringResource(R.string.minutes, min)
        min < 48 * 60 -> stringResource(R.string.hours, min / 60, min % 60)
        min < 60 * 24 * 60 -> stringResource(R.string.days, (hours / 24).roundToInt())
        else -> stringResource(R.string.over_two_months)
    }
}
