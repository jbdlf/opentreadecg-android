package org.opentreadecg.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import org.opentreadecg.app.R
import org.opentreadecg.app.ble.polar.EcgRingBuffer
import org.opentreadecg.app.ui.theme.LocalSignalColors

/** Half of the vertical range, in mV. */
enum class EcgGain(val halfRangeMv: Float, @param:StringRes val label: Int) {
    HIGH(1.0f, R.string.ecg_gain_1_0),
    NORMAL(1.5f, R.string.ecg_gain_1_5),
    LOW(2.5f, R.string.ecg_gain_2_5),
    ;

    fun next(): EcgGain = entries[(ordinal + 1) % entries.size]
}

private const val BUFFER_SAMPLES = 780
private const val SAMPLES_PER_SECOND = 130
private const val VISIBLE_SECONDS = 5
private const val VISIBLE_SAMPLES = VISIBLE_SECONDS * SAMPLES_PER_SECOND

/** Blank strip in front of the sweep, like on a bedside monitor. */
private const val SWEEP_GAP_SAMPLES = 24
private const val BASELINE_SMOOTHING = 0.04f

/** 1st-order ~0.5 Hz DC-blocking high-pass alpha at 130 Hz (display-only; CSV is always raw). */
internal const val DISPLAY_HP_ALPHA = 0.9764f

/** Zero-allocation display-only baseline stabilizer over [count] samples in [source]. */
internal fun highPassFilterInto(source: FloatArray, dest: FloatArray, count: Int, alpha: Float = DISPLAY_HP_ALPHA) {
    if (count <= 0) return
    dest[0] = 0f
    var prevY = 0f
    var prevX = source[0]
    for (i in 1 until count) {
        val x = source[i]
        val y = alpha * (prevY + x - prevX)
        dest[i] = y
        prevY = y
        prevX = x
    }
}

/** Everything the trace needs, allocated once. Only touched on the UI thread. */
private class EcgTrace(private val buffer: EcgRingBuffer) {
    private val samples = FloatArray(BUFFER_SAMPLES)
    private val filtered = FloatArray(BUFFER_SAMPLES)
    private val path = Path()
    private val playhead = EcgPlayhead(maxBacklog = BUFFER_SAMPLES - VISIBLE_SAMPLES)
    private var count = 0
    private var writeSeq = 0L
    private var baselineMv = 0f
    private var hasBaseline = false

    /** Reading this inside a draw block redraws it, without recomposing, when the trace moves. */
    private var frame by mutableIntStateOf(0)

    val onFrame: (Long) -> Unit = { frameNs ->
        val (newCount, newSeq) = buffer.copyLatestInto(samples)
        val cleared = newCount < count
        if (newSeq != writeSeq || cleared) {
            count = newCount
            writeSeq = newSeq
            if (cleared || newCount == 0) hasBaseline = false
            highPassFilterInto(samples, filtered, count)
        }
        if (playhead.advance(frameNs, newSeq) || cleared) {
            updateBaseline()
            frame++
        }
    }

    /** Centers the raw trace on its slowly moving average. */
    private fun updateBaseline() {
        if (count == 0) return
        var sum = 0f
        for (i in 0 until count) sum += samples[i]
        val mean = sum / count
        baselineMv = if (hasBaseline) baselineMv + (mean - baselineMv) * BASELINE_SMOOTHING else mean
        hasBaseline = true
    }

    fun draw(
        scope: DrawScope,
        halfRangeMv: Float,
        stabilizeBaseline: Boolean,
        color: Color,
        stroke: Stroke,
        headRadius: Float,
    ) = with(scope) {
        frame
        val firstSeq = writeSeq - count
        val end = minOf(playhead.position, writeSeq)
        val start = maxOf(firstSeq, end - VISIBLE_SAMPLES + SWEEP_GAP_SAMPLES)
        if (end - start < 2) return@with
        val activeSamples = if (stabilizeBaseline) filtered else samples
        val centerOffset = if (stabilizeBaseline) 0f else baselineMv
        val pxPerSample = size.width / VISIBLE_SAMPLES
        val centerY = size.height / 2
        val pxPerMv = centerY / halfRangeMv
        var x = 0f
        var y = 0f
        path.rewind()
        for (i in (start - firstSeq).toInt() until (end - firstSeq).toInt()) {
            val column = ((firstSeq + i) % VISIBLE_SAMPLES).toInt()
            x = column * pxPerSample
            y = (centerY - (activeSamples[i] - centerOffset) * pxPerMv).coerceIn(0f, size.height)
            if (column == 0 || firstSeq + i == start) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = stroke)
        drawCircle(color, headRadius, Offset(x, y))
    }
}

/**
 * Live ECG that sweeps left to right over calibrated paper. Runs on the frame clock, independent of the
 * 1 Hz metrics. Tapping the waveform cycles the vertical scale; the filter pill toggles display-only
 * 0.5 Hz baseline stabilization without altering the raw recorded CSV.
 */
@Composable
fun EcgWaveform(
    buffer: EcgRingBuffer,
    signalFresh: Boolean,
    noSkinContact: Boolean,
    height: Dp,
    animate: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var gain by rememberSaveable { mutableStateOf(EcgGain.NORMAL) }
    var stabilizeBaseline by rememberSaveable { mutableStateOf(true) }
    val trace = remember(buffer) { EcgTrace(buffer) }
    val colors = MaterialTheme.colorScheme
    val signal = LocalSignalColors.current
    val description = stringResource(R.string.ecg_description)
    var lifecycleStarted by remember { mutableStateOf(true) }
    var visibleInViewport by remember { mutableStateOf(true) }

    LifecycleStartEffect(Unit) {
        lifecycleStarted = true
        onStopOrDispose { lifecycleStarted = false }
    }

    val running = animate && lifecycleStarted && visibleInViewport
    LaunchedEffect(trace, running) {
        if (!running) return@LaunchedEffect
        while (true) withFrameNanos(trace.onFrame)
    }

    Column(
        modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                val bounds = coords.boundsInWindow()
                visibleInViewport = !bounds.isEmpty && bounds.width > 1f && bounds.height > 1f
            }
            .animateContentSize()
            .height(height)
            .clip(MaterialTheme.shapes.medium)
            .background(colors.surfaceContainerLow)
            .semantics { contentDescription = description },
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clickable(onClickLabel = stringResource(R.string.ecg_change_scale)) { gain = gain.next() },
        ) {
            EcgPaper(gain.halfRangeMv, signal.ecg)
            EcgTraceCanvas(
                trace = trace,
                halfRangeMv = gain.halfRangeMv,
                stabilizeBaseline = stabilizeBaseline,
                color = if (signalFresh) signal.ecg else colors.outline,
            )
            if (!noSkinContact) {
                Text(
                    text = stringResource(R.string.ecg_paper_scale),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                    modifier = Modifier.align(Alignment.TopEnd).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        // Below the trace, so nothing ever covers a beat.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                when {
                    noSkinContact -> StatusPill(stringResource(R.string.ecg_no_contact), signal.caution)
                    signalFresh -> StatusPill(stringResource(R.string.ecg_live), signal.ecg)
                    else -> StatusPill(stringResource(R.string.ecg_waiting), signal.neutral)
                }
            }
            StatusPill(
                text = stringResource(if (stabilizeBaseline) R.string.ecg_filter_stabilized else R.string.ecg_filter_raw),
                color = if (stabilizeBaseline) signal.ecg else colors.onSurfaceVariant,
                showDot = false,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.extraLarge)
                    .clickable(onClickLabel = stringResource(R.string.ecg_toggle_filter)) {
                        stabilizeBaseline = !stabilizeBaseline
                    },
            )
            StatusPill(
                text = stringResource(gain.label),
                color = colors.onSurface,
                showDot = false,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.extraLarge)
                    .clickable(onClickLabel = stringResource(R.string.ecg_change_scale)) {
                        gain = gain.next()
                    },
            )
        }
    }
}

@Composable
private fun EcgTraceCanvas(
    trace: EcgTrace,
    halfRangeMv: Float,
    stabilizeBaseline: Boolean,
    color: Color,
) {
    val density = LocalDensity.current
    val stroke = remember(density) {
        Stroke(with(density) { 1.75.dp.toPx() }, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }
    val headRadius = with(density) { 3.5.dp.toPx() }
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        trace.draw(this, halfRangeMv, stabilizeBaseline, color, stroke, headRadius)
    }
}

/**
 * Standard ECG paper: large boxes are 0.2 s by 0.5 mV, with a stronger line every second and every mV.
 * The 0.04 s by 0.1 mV boxes appear only where they are wide enough to read. Lives in its own layer,
 * so the moving trace never redraws it.
 */
@Composable
private fun EcgPaper(halfRangeMv: Float, color: Color) {
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val smallWidth = size.width / (VISIBLE_SECONDS * 25)
        val smallHeight = size.height / (halfRangeMv * 20)
        val showSmall = minOf(smallWidth, smallHeight) >= 5.dp.toPx()
        val thin = 0.5.dp.toPx()
        val thick = 1.dp.toPx()
        for (i in 1 until VISIBLE_SECONDS * 25) {
            if (i % 5 != 0 && !showSmall) continue
            val alpha = if (i % 25 == 0) 0.26f else if (i % 5 == 0) 0.13f else 0.06f
            val x = i * smallWidth
            drawLine(color, Offset(x, 0f), Offset(x, size.height), if (i % 25 == 0) thick else thin, alpha = alpha)
        }
        val rows = (halfRangeMv * 10).toInt()
        for (i in -rows..rows) {
            if (i % 5 != 0 && !showSmall) continue
            val alpha = if (i % 10 == 0) 0.26f else if (i % 5 == 0) 0.13f else 0.06f
            val y = size.height / 2 + i * smallHeight
            drawLine(color, Offset(0f, y), Offset(size.width, y), if (i % 10 == 0) thick else thin, alpha = alpha)
        }
    }
}
