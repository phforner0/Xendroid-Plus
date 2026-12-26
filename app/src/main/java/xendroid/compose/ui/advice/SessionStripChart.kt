package xendroid.compose.ui.advice

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import xendroid.compose.R
import xendroid.compose.sessions.SessionAdvice
import xendroid.compose.sessions.SessionStrip
import xendroid.compose.ui.design.Xd
import xendroid.compose.ui.design.XdText

/** What a slice of the run had besides its FPS, marked under the line. */
internal enum class StripMark(@StringRes val label: Int) {
    SHADERS(R.string.adv_strip_shaders),
    SOUND(R.string.adv_strip_sound),
    HEAT(R.string.adv_strip_heat),
}

private const val MIN_SLICES = 6
private const val THERMAL_SEVERE = 3

/** [strip] if there is a line to draw: six slices or more, some of them with FPS. */
internal fun drawableStrip(strip: SessionStrip?): SessionStrip? =
    strip?.checked()?.takeIf { s -> s.fps.size >= MIN_SLICES && s.fps.any { it >= 0 } }

/** The slices of a checked [strip] that had each mark; a mark none had is left out. -1 (not measured) marks nothing. */
internal fun stripMarks(strip: SessionStrip): Map<StripMark, List<Int>> = StripMark.entries.associateWith { mark ->
    strip.fps.indices.filter { i ->
        when (mark) {
            // Both in the same second, not only in the same slice.
            StripMark.SHADERS -> strip.slowCompiling[i] > 0
            StripMark.SOUND -> strip.concealed[i] > 0
            StripMark.HEAT -> strip.thermal[i] >= THERMAL_SEVERE || strip.batteryDeciC[i] >= SessionAdvice.HOT_BATTERY_C * 10
        }
    }
}.filterValues { it.isNotEmpty() }

/** FPS over the session; [strip] comes from [drawableStrip]. A screen reader gets one sentence, not the points. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SessionStripChart(strip: SessionStrip, modifier: Modifier = Modifier) {
    val c = Xd.colors
    val marks = remember(strip) { stripMarks(strip) }
    val active = strip.fps.filter { it >= 0 }
    val names = marks.keys.map { stringResource(it.label) }
    val said = (listOf(stringResource(R.string.adv_strip_say, active.min(), active.max())) + names).joinToString("; ")
    fun colorOf(mark: StripMark): Color = when (mark) {
        StripMark.SHADERS -> c.warnTone.ink
        StripMark.SOUND -> c.fg2
        StripMark.HEAT -> c.errorTone.ink
    }
    val line = c.acc
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = said }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth().height(72.dp)) {
            val rowHeight = 6.dp.toPx()
            val area = size.height - marks.size * rowHeight
            val step = size.width / strip.fps.size
            val top = maxOf(active.max(), 30).toFloat()
            fun at(i: Int) = Offset((i + 0.5f) * step, area - strip.fps[i] / top * (area - 2.dp.toPx()))
            // A pause breaks the line: nothing was measured there.
            var from = 0
            while (from < strip.fps.size) {
                var to = from
                while (to < strip.fps.size && strip.fps[to] >= 0) to++
                if (to > from) {
                    fun run() = Path().apply {
                        moveTo(from * step, at(from).y)
                        for (i in from until to) lineTo(at(i).x, at(i).y)
                        lineTo(to * step, at(to - 1).y)
                    }
                    val under = run().apply {
                        lineTo(to * step, area)
                        lineTo(from * step, area)
                        close()
                    }
                    drawPath(under, line.copy(alpha = 0.16f))
                    drawPath(run(), line, style = Stroke(width = 2.dp.toPx()))
                }
                from = to + 1
            }
            // One row per kind of mark, so they do not rely on their colors to be told apart.
            marks.entries.forEachIndexed { row, (mark, slices) ->
                for (i in slices) drawRect(colorOf(mark), Offset(i * step, area + row * rowHeight + 2.dp.toPx()),
                    Size(maxOf(1f, step - 1.dp.toPx()), rowHeight - 2.dp.toPx()))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.adv_strip), style = XdText.note, color = c.fg3)
            // Listed in the order of the rows under the line.
            for (mark in marks.keys) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(8.dp).background(colorOf(mark)))
                Text(stringResource(mark.label), style = XdText.note, color = c.fg3)
            }
        }
    }
}
