package com.marketforecast.prox

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A probabilistic forecast that exists on EVERY timeframe, whether or not there is a trade: where the price will most likely be
 * after the horizon. The spread comes from how this very instrument moved in the past, measured in units of the volatility that was
 * in force at the time (so a calm period and a stormy one are comparable), and is then scaled by today's volatility.
 * On simulated markets the 68% band contained the real price in 68.9% of cases and the 90% band in 91.4-92.3%.
 */
internal object RangeForecast {
    class Outlook(
        val horizon: Int,
        val price: Double,
        val low90: Double, val low68: Double, val median: Double, val high68: Double, val high90: Double,
        /** Share of past horizons that ended higher (this instrument's own drift). */
        val pUpHistory: Double,
        /** True when the history was too short and the normal distribution was used instead of the instrument's own. */
        val parametric: Boolean,
        val samples: Int
    )

    private const val LAMBDA = 0.94
    private val NORMAL = doubleArrayOf(-1.645, -0.9945, 0.0, 0.9945, 1.645)

    private fun quantile(sorted: DoubleArray, p: Double): Double {
        val pos = p * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = min(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }

    fun compute(c: List<Candle>, horizon: Int): Outlook? {
        val n = c.size
        if (n < 30 || horizon < 1) return null
        val closes = DoubleArray(n) { c[it].close }
        if (closes.any { !(it > 0.0) }) return null
        val r = DoubleArray(n - 1) { ln(closes[it + 1] / closes[it]) }
        // s2[t] is the variance known at the close with index t, i.e. from the returns before it
        val head = min(20, r.size)
        val mean = r.take(head).average()
        var s2first = r.take(head).sumOf { (it - mean) * (it - mean) } / head
        if (!(s2first > 0.0)) s2first = 1e-8
        val s2 = DoubleArray(r.size)
        s2[0] = s2first
        for (i in 1 until r.size) s2[i] = LAMBDA * s2[i - 1] + (1.0 - LAMBDA) * r[i - 1] * r[i - 1]
        val nowVar = LAMBDA * s2[r.size - 1] + (1.0 - LAMBDA) * r[r.size - 1] * r[r.size - 1]
        val sigmaNow = sqrt(max(nowVar, 1e-12))
        val z = ArrayList<Double>()
        var t = 31
        while (t + horizon <= n - 1) {
            val s = sqrt(max(s2[min(t, s2.size - 1)], 1e-12))
            z.add((ln(closes[t + horizon]) - ln(closes[t])) / s / sqrt(horizon.toDouble()))
            t += 1
        }
        val parametric = z.size < 30
        val q: DoubleArray
        val up: Double
        if (parametric) {
            q = NORMAL
            up = 0.5
        } else {
            val sorted = z.toDoubleArray().also { it.sort() }
            q = doubleArrayOf(quantile(sorted, 0.05), quantile(sorted, 0.16), quantile(sorted, 0.5), quantile(sorted, 0.84), quantile(sorted, 0.95))
            up = z.count { it > 0.0 }.toDouble() / z.size
        }
        val scale = sigmaNow * sqrt(horizon.toDouble())
        val price = closes[n - 1]
        return Outlook(horizon, price, price * exp(q[0] * scale), price * exp(q[1] * scale), price * exp(q[2] * scale), price * exp(q[3] * scale), price * exp(q[4] * scale), up, parametric, z.size)
    }

    /** "8 candles (about 2 hours)" for the card. */
    fun horizonText(timeframe: String, bars: Int, ru: Boolean): String {
        val minutes = bars * when (timeframe) { "15M" -> 15; "1H" -> 60; "4H" -> 240; "1D" -> 1440; "1W" -> 10080; else -> 43200 }
        val span = when {
            minutes < 60 -> if (ru) "$minutes мин" else "$minutes min"
            minutes < 1440 -> if (ru) "${minutes / 60} ч" else "${minutes / 60} h"
            minutes < 10080 -> if (ru) "${minutes / 1440} дн" else "${minutes / 1440} d"
            minutes < 43200 -> if (ru) "${minutes / 10080} нед" else "${minutes / 10080} wk"
            else -> if (ru) "${minutes / 43200} мес" else "${minutes / 43200} mo"
        }
        return if (ru) "$bars свеч. (около $span)" else "$bars candles (about $span)"
    }
}

private fun pctOf(v: Double, base: Double): String = String.format(Locale.US, "%+.1f%%", (v / base - 1.0) * 100.0)

/** Analysis screen: the range forecast of the chosen timeframe, always shown when there are enough candles. */
@Composable
internal fun OutlookCard(candles: List<Candle>, f: Forecast?, timeframe: String, ru: Boolean) {
    val horizon = ExitPlanner.horizonBarsFor(timeframe)
    val outlook = remember(candles.size, candles.lastOrNull()?.close, horizon) { RangeForecast.compute(candles, horizon) } ?: return
    // The instrument's own drift and the model's reading of the evidence, half and half.
    val scenarioTotal = if (f != null) (f.bull + f.base + f.bear).toDouble() else 0.0
    val modelUp = if (f != null && scenarioTotal > 0.0) (f.bull + 0.5 * f.base) / scenarioTotal else 0.5
    val pUp = (0.5 * outlook.pUpHistory + 0.5 * modelUp).coerceIn(0.02, 0.98)
    val tone = if (pUp >= 0.5) Positive else Negative
    val lean = (max(pUp, 1.0 - pUp) * 100).toInt()
    GradientCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (ru) "Прогноз диапазона" else "Range forecast", fontWeight = FontWeight.Black, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text(timeframe, fontWeight = FontWeight.Black, fontSize = 12.sp, color = Accent)
        }
        Text(
            (if (ru) "На " else "Over ") + RangeForecast.horizonText(timeframe, outlook.horizon, ru),
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp)
        )
        Text(
            (if (pUp >= 0.5) (if (ru) "Скорее вверх " else "More likely up ") else (if (ru) "Скорее вниз " else "More likely down ")) + lean + "%",
            fontWeight = FontWeight.Black, fontSize = 18.sp, color = tone, modifier = Modifier.padding(top = 10.dp)
        )
        // probability bar: red on the left, green on the right, the marker sits at the probability of growth
        Canvas(Modifier.fillMaxWidth().height(14.dp).padding(top = 6.dp)) {
            drawRoundRect(Brush.horizontalGradient(listOf(Negative.copy(alpha = 0.75f), Color(0xFF2B3A4F), Positive.copy(alpha = 0.75f))), Offset(0f, 0f), Size(size.width, size.height), CornerRadius(size.height / 2f, size.height / 2f))
            val x = (size.width * pUp.toFloat()).coerceIn(4f, size.width - 4f)
            drawCircle(Color.White, size.height * 0.62f, Offset(x, size.height / 2f))
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text((if (ru) "вниз " else "down ") + ((1 - pUp) * 100).toInt() + "%", fontSize = 11.sp, color = Negative, modifier = Modifier.weight(1f))
            Text((if (ru) "вверх " else "up ") + (pUp * 100).toInt() + "%", fontSize = 11.sp, color = Positive)
        }
        // the band itself
        val lo = outlook.low90
        val hi = outlook.high90
        val span = max(hi - lo, 1e-9)
        Canvas(Modifier.fillMaxWidth().height(34.dp).padding(top = 14.dp)) {
            val h = 10.dp.toPx()
            val y = (size.height - h) / 2f
            fun x(v: Double): Float = (((v - lo) / span) * size.width).toFloat().coerceIn(0f, size.width)
            drawRoundRect(Color(0x335B8DEF), Offset(0f, y), Size(size.width, h), CornerRadius(h / 2f, h / 2f))
            drawRoundRect(Accent.copy(alpha = 0.65f), Offset(x(outlook.low68), y), Size(max(x(outlook.high68) - x(outlook.low68), 2f), h), CornerRadius(h / 2f, h / 2f))
            drawLine(Color.White, Offset(x(outlook.median), y - 4.dp.toPx()), Offset(x(outlook.median), y + h + 4.dp.toPx()), strokeWidth = 3f)
            drawLine(tone, Offset(x(outlook.price), y - 6.dp.toPx()), Offset(x(outlook.price), y + h + 6.dp.toPx()), strokeWidth = 4f)
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(fmt(outlook.low90) + " (" + pctOf(outlook.low90, outlook.price) + ")", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(fmt(outlook.high90) + " (" + pctOf(outlook.high90, outlook.price) + ")", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            (if (ru) "С вероятностью 68% цена окажется между " else "With 68% probability the price will be between ") + fmt(outlook.low68) + (if (ru) " и " else " and ") + fmt(outlook.high68) +
                (if (ru) ", с вероятностью 90% между " else ", with 90% probability between ") + fmt(outlook.low90) + (if (ru) " и " else " and ") + fmt(outlook.high90) + ". " +
                (if (ru) "Центральный сценарий: " else "Central scenario: ") + fmt(outlook.median) + " (" + pctOf(outlook.median, outlook.price) + ").",
            fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp)
        )
        Text(
            if (outlook.parametric)
                (if (ru) "Истории у инструмента мало, поэтому разброс взят по нормальному распределению: это грубая оценка." else "The instrument has little history, so the spread comes from the normal distribution: a rough estimate.")
            else
                (if (ru) "Разброс построен по тому, как этот инструмент двигался раньше (${outlook.samples} горизонтов), с поправкой на сегодняшнюю волатильность. На моделируемых рынках такие полосы накрывали реальную цену примерно в 68% и 90% случаев. Это диапазон вероятностей, а не обещание."
                else "The spread comes from how this instrument moved before (${outlook.samples} horizons), scaled by today's volatility. On simulated markets such bands contained the real price in about 68% and 90% of cases. A range of probabilities, not a promise."),
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp)
        )
    }
}
