package com.fourierwatch.clock.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.fourierwatch.clock.fourier.FourierContour
import com.fourierwatch.clock.fourier.FourierGlyph
import com.fourierwatch.clock.fourier.FourierGlyphFactory
import com.fourierwatch.clock.lyrics.CoverGlow
import com.fourierwatch.clock.lyrics.LyricFrame
import com.fourierwatch.clock.lyrics.LyricKind
import com.fourierwatch.clock.pomodoro.PomodoroPhase
import com.fourierwatch.clock.pomodoro.PomodoroState
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The minute plot. The hour sits in the plate's top-left corner with a hollow
 * ring colon, the date keeps its top-right, and the minute is the only
 * coloured object, two plain digits in the plate's bottom-right corner. The
 * minute pen traces both digits in one pass per minute, lifting between them
 * and closing exactly as the next minute begins; the hour pen traces its
 * digits once over the whole hour, so each figure is drawn at the pace of the
 * unit it names. The hour keeps the ink colour, so either figure can be
 * traced or drawn as a plain outline.
 */
class FourierClockRenderer(context: Context, faceTypeface: Typeface? = null) {

    private val typeface = faceTypeface ?: FaceFonts.bold(context)

    private var lastMinute = -1
    private var minuteChangedAt = 0L
    private var lastHour = Long.MIN_VALUE
    private var hourChangedAt = 0L

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val serif = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("serif", Typeface.NORMAL)
    }
    private val mono = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("monospace", Typeface.NORMAL)
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val chrome = FaceChrome()
    private val gradients = HashMap<Long, LinearGradient>()
    // Scratch storage reused across frames and glyphs: the wet paths of the
    // pen for this frame, and the one partial outline built per frame.
    private val wet = ArrayList<Path>(8)
    private val wetScratch = Path()

    /** Replays the trace for the current minute, e.g. when the preview is tapped. */
    fun restartTrace(nowMs: Long) {
        minuteChangedAt = nowMs
    }

    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        time: LocalDateTime,
        style: ClockStyle,
        nowMs: Long,
        compact: Boolean,
        dark: Boolean,
        animate: Boolean = true,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        pomodoro: PomodoroState? = null,
        lyrics: LyricFrame? = null,
    ) {
        if (width <= 0f || height <= 0f) return

        val base = FaceTheme.of(style.palette, dark)
        // A playing track's sleeve tints the pen halos: the minute takes its
        // dominant colour, the hour its second; the lyric line borrows the
        // dominant one. With no sleeve (or the toggles off) the face keeps its
        // signal colour and the hour stays pure ink.
        val sleeve = if (style.coverGlow || style.lyricGlow) {
            lyrics?.cover?.let { CoverGlow.of(it, dark) }
        } else {
            null
        }
        val theme = if (style.coverGlow && sleeve != null) {
            base.copy(signal = sleeve.primary, signalAlt = sleeve.secondary)
        } else {
            base
        }
        // The lyric line keeps its own switch: it can carry the sleeve's halo
        // even when the pens are left on the palette's signal colour.
        val lyricHalo = if (style.lyricGlow) sleeve?.primary else null
        fill.shader = null
        fill.color = theme.background
        fill.alpha = 255
        canvas.drawRect(0f, 0f, width, height, fill)

        canvas.save()
        canvas.translate(offsetX, offsetY)
        if (compact) {
            drawCompact(canvas, width, height, time, style, theme, nowMs, animate)
        } else {
            drawFull(canvas, width, height, time, style, theme, nowMs, animate, pomodoro, lyrics, lyricHalo)
        }
        canvas.restore()
    }

    private fun drawFull(
        canvas: Canvas,
        width: Float,
        height: Float,
        time: LocalDateTime,
        style: ClockStyle,
        theme: FaceTheme,
        nowMs: Long,
        animate: Boolean,
        pomodoro: PomodoroState?,
        lyrics: LyricFrame?,
        lyricHalo: Int?,
    ) {
        if (width > height) {
            val layout = landscapeLayout(width, height)
            val pad = height * LANDSCAPE_PAD
            // The spread needs a column wide enough to set the instruments and
            // enough paper left and right of it; squarer landscape falls back
            // to the portrait stack, which needs no side room.
            if (layout.column.width() >= height * LANDSCAPE_COLUMN_MIN &&
                layout.column.right <= width - pad
            ) {
                drawLandscape(canvas, height, time, style, theme, nowMs, animate, pomodoro, lyrics, lyricHalo, layout)
                return
            }
        }

        val formulaSize = height * 0.026f
        val formulaGap = height * 0.050f
        val formulaHeight = formulaSize * 1.15f
        val spectrumHeight = height * 0.070f
        val spectrumGap = height * 0.030f

        val pad = width * 0.075f
        val plotSide = min(width - pad * 2f, height * 0.58f)
        val unit = plotSide
        val pomodoroHeight = pomodoroBlockHeight(unit, pomodoro)
        val lyricHeight = lyricBlockHeight(unit, lyrics)
        val lyricGap = if (lyricHeight > 0f) height * 0.030f else 0f
        val total = plotSide + formulaGap + formulaHeight + spectrumGap + spectrumHeight +
            if (lyricHeight > 0f) lyricGap + lyricHeight else 0f
        val top = (height - total) / 2f
        val plotLeft = (width - plotSide) / 2f
        val plot = RectF(plotLeft, top, plotLeft + plotSide, top + plotSide)
        val formulaBaseline = plot.bottom + formulaGap + formulaSize
        val spectrumTop = formulaBaseline + spectrumGap
        val spectrumBottom = spectrumTop + spectrumHeight
        val spectrumRight = plot.right - unit * (TIMER_WIDTH + TIMER_GAP)

        val minuteGlyph = glyph("%02d".format(Locale.US, time.minute), typeface)
        val phase = phase(nowMs, time, animate)

        chrome.drawPlot(canvas, plot, theme)
        drawPlateAnnotations(canvas, plot, time, style, theme, nowMs, animate)
        drawMinuteAt(canvas, plot, minuteGlyph, theme, style, phase, animate)

        chrome.drawFormula(canvas, plot.left, formulaBaseline, plot.right, theme, formulaSize)
        val primary = minuteGlyph.contours.maxByOrNull { it.length }
        chrome.drawSpectrum(
            canvas = canvas,
            left = plot.left,
            top = spectrumTop,
            right = spectrumRight,
            bottom = spectrumBottom,
            harmonics = primary?.harmonics ?: emptyList(),
            theme = theme,
        )

        // The timer stands at the chart's upper right, in the room the
        // spectrum's short tail leaves, and its rule closes on the chart's
        // baseline; the lyric sheet then sits directly under the chart. The
        // whole stack is centred, so no dead band opens between the blocks.
        if (pomodoroHeight > 0f) {
            drawPomodoroBlock(
                canvas = canvas,
                left = plot.right - unit * TIMER_WIDTH,
                top = spectrumBottom - unit * pomodoroDrawnHeight(),
                right = plot.right,
                unit = unit,
                pomodoro = pomodoro!!,
                nowMs = nowMs,
                theme = theme,
                alignRight = true,
            )
        }
        if (lyricHeight > 0f) {
            drawLyricsBlock(
                canvas = canvas,
                left = plot.left,
                top = spectrumBottom + lyricGap,
                right = plot.right,
                unit = unit,
                lyrics = lyrics!!,
                theme = theme,
                lyricHalo = lyricHalo,
            )
        }
    }

    /** The plate on the left; the instrument column on the right. */
    private class LandscapeLayout(
        val plot: RectF,
        val column: RectF,
    )

    private fun landscapeLayout(width: Float, height: Float): LandscapeLayout {
        val pad = height * LANDSCAPE_PAD
        val plotSide = height - pad * 2f
        val gutter = width * LANDSCAPE_GUTTER
        // A measured column, not whatever is left of the screen: a fixed share
        // of the width, capped so its type never outgrows the plate, and
        // clipped to the paper actually left. Plate, gutter and column are
        // then centred as one spread with equal margins.
        val columnWidth = min(width * LANDSCAPE_COLUMN, height * LANDSCAPE_UNIT_MAX)
            .coerceAtMost(width - pad * 2f - plotSide - gutter)
        val total = plotSide + gutter + columnWidth
        val left = max(pad, (width - total) / 2f)
        val plot = RectF(left, pad, left + plotSide, height - pad)
        val column = RectF(plot.right + gutter, pad, plot.right + gutter + columnWidth, height - pad)
        return LandscapeLayout(plot, column)
    }

    /**
     * Landscape is a centred spread, not a face pushed against one edge: the
     * plate and the instrument column share one baseline grid, with equal
     * paper margins left and right. The column opens with the equation and its
     * harmonic range, then the minute's real spectrum with the pomodoro readout
     * in the room to its right — the timer's rule closes on the chart's axis —
     * and the lyric sheet below it, a sleeve and the sung line, as the
     * column's featured block. The whole stack is centred in the column so no
     * dead band opens between the chart and the song.
     */
    private fun drawLandscape(
        canvas: Canvas,
        height: Float,
        time: LocalDateTime,
        style: ClockStyle,
        theme: FaceTheme,
        nowMs: Long,
        animate: Boolean,
        pomodoro: PomodoroState?,
        lyrics: LyricFrame?,
        lyricHalo: Int?,
        layout: LandscapeLayout,
    ) {
        val plot = layout.plot
        val column = layout.column
        val unit = min(column.width(), height * LANDSCAPE_UNIT_MAX)
        val formulaSize = min(height * 0.040f, column.width() * 0.062f)

        val spectrumHeight = height * 0.15f
        val spectrumWidth = column.width() - unit * (TIMER_WIDTH + TIMER_GAP)
        val pomodoroHeight = pomodoroBlockHeight(unit, pomodoro)
        val lyricHeight = lyricBlockHeight(unit, lyrics)
        val lyricGap = if (lyricHeight > 0f) height * 0.055f else 0f

        val stackHeight = formulaSize * 2.55f + spectrumHeight + lyricGap + lyricHeight
        val stackTop = column.top + ((column.height() - stackHeight) / 2f).coerceAtLeast(0f)
        val formulaBaseline = stackTop + formulaSize
        val spectrumTop = formulaBaseline + formulaSize * 1.55f
        val spectrumBottom = spectrumTop + spectrumHeight

        val minuteGlyph = glyph("%02d".format(Locale.US, time.minute), typeface)
        val phase = phase(nowMs, time, animate)

        chrome.drawPlot(canvas, plot, theme)
        drawPlateAnnotations(canvas, plot, time, style, theme, nowMs, animate)
        drawMinuteAt(canvas, plot, minuteGlyph, theme, style, phase, animate)

        // Header: the equation on the left, its harmonic range on the right.
        chrome.drawFormula(canvas, column.left, formulaBaseline, column.right, theme, formulaSize)

        // The minute's real coefficients, directly under the equation they
        // come from, kept to the left of the timer so the chart does not
        // stretch its long tail of small harmonics into a dotted rule.
        val primary = minuteGlyph.contours.maxByOrNull { it.length }
        chrome.drawSpectrum(
            canvas = canvas,
            left = column.left,
            top = spectrumTop,
            right = column.left + spectrumWidth,
            bottom = spectrumBottom,
            harmonics = primary?.harmonics ?: emptyList(),
            theme = theme,
            labelSize = height * 0.022f,
        )

        // The timer stands at the chart's upper right and shares its baseline:
        // the readout is set against the column's right margin, under the
        // harmonic range, and its rule closes on the spectrum's axis.
        if (pomodoroHeight > 0f) {
            drawPomodoroBlock(
                canvas = canvas,
                left = column.right - unit * TIMER_WIDTH,
                top = spectrumBottom - unit * pomodoroDrawnHeight(),
                right = column.right,
                unit = unit,
                pomodoro = pomodoro!!,
                nowMs = nowMs,
                theme = theme,
                alignRight = true,
            )
        }

        if (lyricHeight > 0f) {
            drawLyricsBlock(
                canvas = canvas,
                left = column.left,
                top = spectrumBottom + lyricGap,
                right = column.right,
                unit = unit,
                lyrics = lyrics!!,
                theme = theme,
                lyricHalo = lyricHalo,
            )
        }
    }

    /**
     * Hour in the plate's top-left corner, date in its top-right. The hour is
     * plotted by the same Fourier pen as the minute but keeps the ink colour,
     * so the minute stays the only gradient figure; its colon is two hollow
     * rings held a little off the digits. The hour pen takes the whole hour to
     * trace its digits — one pass per hour, closing as the next hour begins.
     * The minute figure fills the plate's bottom-right, opposite the hour.
     */
    private fun drawPlateAnnotations(
        canvas: Canvas,
        plot: RectF,
        time: LocalDateTime,
        style: ClockStyle,
        theme: FaceTheme,
        nowMs: Long,
        animate: Boolean,
    ) {
        val cell = plot.width() / 8f
        val margin = cell * 0.55f
        val hourMargin = cell * 0.72f

        val hour = if (style.use24Hour) time.hour else ((time.hour + 11) % 12) + 1
        val hourGlyph = glyph("%02d".format(Locale.US, hour), typeface)
        val hourProgress = hourPhase(nowMs, time, animate)
        val hourSize = plot.width() * HOUR_SCALE
        val hourWidth = hourGlyph.width * hourSize
        val hourCx = plot.left + hourMargin + hourWidth / 2f
        val hourCy = plot.top + hourMargin + hourSize / 2f
        if (style.fourierHour) {
            drawGlyphTrace(
                canvas = canvas,
                glyph = hourGlyph,
                cx = hourCx,
                cy = hourCy,
                size = hourSize,
                theme = theme,
                style = style,
                phase = hourProgress,
                animate = animate,
                fourier = true,
                ink = true,
            )
        } else {
            drawInkGlyph(canvas, hourGlyph, hourCx, hourCy, hourSize, theme)
        }

        // The colon reads as part of the time: two hollow ink rings, set off
        // from the hour's last digit.
        stroke.shader = null
        stroke.color = theme.ink
        stroke.alpha = 220
        stroke.strokeWidth = hourSize * 0.009f
        val ring = hourSize * 0.052f
        val ringX = hourCx + hourWidth / 2f + hourSize * 0.20f
        canvas.drawCircle(ringX, hourCy - hourSize * 0.09f, ring, stroke)
        canvas.drawCircle(ringX, hourCy + hourSize * 0.09f, ring, stroke)
        stroke.alpha = 255

        val dateSize = plot.width() * 0.062f
        serif.textAlign = Paint.Align.RIGHT
        serif.textSize = dateSize
        serif.color = theme.ink
        serif.alpha = 235
        canvas.drawText(
            "${time.monthValue}月${time.dayOfMonth}日",
            plot.right - margin,
            plot.top + margin + dateSize * 0.95f,
            serif,
        )
        serif.textSize = dateSize * 0.82f
        serif.color = theme.inkMuted
        serif.alpha = 210
        canvas.drawText(
            WEEKDAYS[time.dayOfWeek.value - 1],
            plot.right - margin,
            plot.top + margin + dateSize * 2.05f,
            serif,
        )
        serif.textAlign = Paint.Align.LEFT
        serif.alpha = 255
    }

    private fun pomodoroBlockHeight(unit: Float, pomodoro: PomodoroState?): Float {
        if (pomodoro == null || pomodoro.phase == PomodoroPhase.IDLE) return 0f
        return unit * (POMODORO_LABEL * 1.2f + POMODORO_TIME * 1.05f + POMODORO_RULE_GAP)
    }

    /** The block's drawn height as a factor of the unit: label baseline to rule. */
    private fun pomodoroDrawnHeight(): Float =
        POMODORO_LABEL + POMODORO_TIME * 1.05f + POMODORO_RULE_GAP

    /**
     * The pomodoro instrument: phase over a monospace countdown, closed by a
     * thin rule that fills as the phase runs down. It carries no signal colour
     * — the minute pen stays the only warm accent on the face. [alignRight]
     * sets the readout against the block's right edge for the landscape
     * column, where it shares the margin with the harmonic range.
     */
    private fun drawPomodoroBlock(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        unit: Float,
        pomodoro: PomodoroState,
        nowMs: Long,
        theme: FaceTheme,
        alignRight: Boolean = false,
    ) {
        val label = when (pomodoro.phase) {
            PomodoroPhase.FOCUS -> "专注"
            PomodoroPhase.SHORT_BREAK -> "短休"
            PomodoroPhase.LONG_BREAK -> "长休"
            PomodoroPhase.IDLE -> return
        }
        val labelSize = unit * POMODORO_LABEL
        val timeSize = unit * POMODORO_TIME
        val remaining = pomodoro.remainingAt(nowMs)
        val labelBaseline = top + labelSize

        serif.textSize = labelSize
        serif.color = theme.ink
        serif.alpha = 225
        if (alignRight) {
            serif.textAlign = Paint.Align.RIGHT
            if (!pomodoro.running) {
                serif.textSize = labelSize * 0.72f
                serif.color = theme.inkMuted
                serif.alpha = 210
                canvas.drawText("暂停", right, labelBaseline, serif)
                val pauseWidth = serif.measureText("暂停")
                serif.textSize = labelSize
                serif.color = theme.ink
                serif.alpha = 225
                canvas.drawText(label, right - pauseWidth - labelSize * 0.35f, labelBaseline, serif)
            } else {
                canvas.drawText(label, right, labelBaseline, serif)
            }
        } else {
            serif.textAlign = Paint.Align.LEFT
            canvas.drawText(label, left, labelBaseline, serif)
            if (!pomodoro.running) {
                val labelWidth = serif.measureText(label)
                serif.textSize = labelSize * 0.72f
                serif.color = theme.inkMuted
                serif.alpha = 210
                canvas.drawText("暂停", left + labelWidth + labelSize * 0.35f, labelBaseline, serif)
            }
        }

        val totalSeconds = ((remaining + 999L) / 1000L).coerceAtLeast(0L)
        val clock = "%02d:%02d".format(Locale.US, totalSeconds / 60L, totalSeconds % 60L)
        mono.textAlign = if (alignRight) Paint.Align.RIGHT else Paint.Align.LEFT
        mono.textSize = timeSize
        mono.color = theme.ink
        mono.alpha = 235
        val timeBaseline = labelBaseline + timeSize * 1.05f
        canvas.drawText(clock, if (alignRight) right else left, timeBaseline, mono)

        val ruleY = timeBaseline + unit * POMODORO_RULE_GAP
        stroke.shader = null
        stroke.strokeWidth = 1.4f
        stroke.color = theme.inkMuted
        stroke.alpha = 55
        canvas.drawLine(left, ruleY, right, ruleY, stroke)
        val progress = if (pomodoro.totalMs > 0L) {
            (1f - remaining.toFloat() / pomodoro.totalMs).coerceIn(0f, 1f)
        } else {
            0f
        }
        if (progress > 0f) {
            stroke.color = theme.ink
            stroke.alpha = 190
            canvas.drawLine(left, ruleY, left + (right - left) * progress, ruleY, stroke)
        }

        stroke.alpha = 255
        mono.alpha = 255
        serif.alpha = 255
        mono.textAlign = Paint.Align.LEFT
        serif.textAlign = Paint.Align.LEFT
    }

    private fun lyricTextHeight(unit: Float, hasTranslation: Boolean): Float =
        unit * (LYRIC_TRACK + LYRIC_GAP + LYRIC_CURRENT * 2f * LYRIC_LINE_HEIGHT +
            (if (hasTranslation) {
                LYRIC_TRANSLATION_GAP + LYRIC_TRANSLATION * LYRIC_TRANSLATION_HEIGHT
            } else {
                0f
            }) +
            LYRIC_RULE_GAP + LYRIC_NEXT * LYRIC_NEXT_HEIGHT)

    private fun lyricBlockHeight(unit: Float, lyrics: LyricFrame?): Float {
        if (lyrics == null) return 0f
        val text = lyricTextHeight(unit, lyrics.hasTranslation)
        val cover = if (lyrics.cover != null) unit * LYRIC_COVER else 0f
        return max(text, cover)
    }

    /**
     * The lyric instrument: the album sleeve, the track over the current line,
     * the line's progress as a hairline rule, and the coming line below. The
     * sleeve is pinned to the sheet with a hairline edge and center-cropped to
     * a square; the current line is set in the face's ink, larger than any
     * other readout, and wrapped to two lines, bottom-aligned so the block does
     * not jump as lines change. Everything else is muted. With no synced lyric
     * the block says so and keeps its height, so the plate stays still when a
     * song starts or the lookup resolves.
     */
    private fun drawLyricsBlock(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        unit: Float,
        lyrics: LyricFrame,
        theme: FaceTheme,
        lyricHalo: Int?,
    ) {
        val cover = lyrics.cover
        val coverSide = if (cover != null) unit * LYRIC_COVER else 0f
        val coverGap = if (cover != null) unit * LYRIC_COVER_GAP else 0f
        val textLeft = left + coverSide + coverGap
        val width = right - textLeft
        val trackSize = unit * LYRIC_TRACK
        val currentSize = unit * LYRIC_CURRENT
        val nextSize = unit * LYRIC_NEXT
        val lineHeight = currentSize * LYRIC_LINE_HEIGHT
        val translationSize = unit * LYRIC_TRANSLATION
        val textHeight = lyricTextHeight(unit, lyrics.hasTranslation)
        val blockHeight = max(textHeight, coverSide)

        if (cover != null) {
            // Center-crop to a square so the sleeve keeps its proportion, and
            // pin it with a hairline rather than a card.
            val side = min(cover.width, cover.height)
            val insetX = (cover.width - side) / 2
            val insetY = (cover.height - side) / 2
            val src = Rect(insetX, insetY, insetX + side, insetY + side)
            val dst = RectF(left, top, left + coverSide, top + coverSide)
            canvas.drawBitmap(cover, src, dst, bitmapPaint)
            stroke.shader = null
            stroke.strokeWidth = 1f
            stroke.color = theme.inkMuted
            stroke.alpha = 70
            canvas.drawRect(dst, stroke)
            stroke.alpha = 255
        }

        // The words sit against the sleeve, centred on it when it is the
        // taller of the two.
        val textTop = top + (blockHeight - textHeight) / 2f

        // Track: title and artist, with the paused state appended quietly.
        var track = lyrics.title
        if (lyrics.artist.isNotBlank()) track += " — ${lyrics.artist}"
        if (!lyrics.playing) track += " · 暂停"
        serif.textAlign = Paint.Align.LEFT
        serif.textSize = trackSize
        serif.color = theme.inkMuted
        serif.alpha = 200
        drawEllipsized(canvas, track, textLeft, textTop + trackSize, width, serif)

        val currentTop = textTop + trackSize + unit * LYRIC_GAP
        val firstBaseline = currentTop + currentSize
        val secondBaseline = firstBaseline + lineHeight

        val current = if (lyrics.kind == LyricKind.SYNCED) lyrics.line else null
        if (current != null) {
            serif.textSize = currentSize
            if (lyricHalo != null) {
                // A faint halo in the sleeve's dominant colour, behind the one
                // line the eye is on; the paper itself stays unlit. Two stroke
                // passes, wide and barely there then narrow and a step
                // brighter, the way the pen halos are built — a shadow layer
                // does not show on the face's hardware canvas.
                serif.style = Paint.Style.STROKE
                serif.strokeJoin = Paint.Join.ROUND
                serif.color = lyricHalo
                serif.alpha = 20
                serif.strokeWidth = currentSize * 0.42f
                drawWrapped(canvas, current, textLeft, firstBaseline, secondBaseline, width, serif)
                serif.alpha = 34
                serif.strokeWidth = currentSize * 0.18f
                drawWrapped(canvas, current, textLeft, firstBaseline, secondBaseline, width, serif)
                serif.style = Paint.Style.FILL
            }
            serif.color = theme.ink
            serif.alpha = 235
            drawWrapped(canvas, current, textLeft, firstBaseline, secondBaseline, width, serif)

            val currentBottom = currentTop + lineHeight * 2f
            // The translation belongs to the current line and sits directly
            // under it; its row is reserved for the whole track so the rule
            // and the coming line never move as translated and untranslated
            // lines alternate. A line with no translation leaves the row quiet.
            var ruleTop = currentBottom
            if (lyrics.hasTranslation) {
                val translationTop = currentBottom + unit * LYRIC_TRANSLATION_GAP
                val translation = lyrics.translation
                if (translation != null) {
                    serif.textSize = translationSize
                    serif.color = theme.ink
                    serif.alpha = 185
                    drawEllipsized(
                        canvas, translation, textLeft, translationTop + translationSize, width, serif,
                    )
                }
                ruleTop = translationTop + unit * LYRIC_TRANSLATION * LYRIC_TRANSLATION_HEIGHT
            }
            val ruleY = ruleTop + unit * LYRIC_RULE_GAP
            stroke.shader = null
            stroke.strokeWidth = 1.4f
            stroke.color = theme.inkMuted
            stroke.alpha = 55
            canvas.drawLine(textLeft, ruleY, right, ruleY, stroke)
            if (lyrics.progress > 0f) {
                stroke.color = theme.ink
                stroke.alpha = 170
                canvas.drawLine(textLeft, ruleY, textLeft + width * lyrics.progress.coerceIn(0f, 1f), ruleY, stroke)
            }
            stroke.alpha = 255

            val next = lyrics.next
            if (next != null) {
                serif.textSize = nextSize
                serif.color = theme.inkMuted
                serif.alpha = 190
                drawEllipsized(canvas, next, textLeft, ruleY + nextSize * 1.2f, width, serif)
            }
        } else {
            val placeholder = when (lyrics.kind) {
                LyricKind.LOADING -> "…"
                LyricKind.INSTRUMENTAL -> "纯音乐"
                LyricKind.SYNCED, LyricKind.NONE -> "暂无同步歌词"
            }
            serif.textSize = currentSize * 0.80f
            serif.color = theme.inkMuted
            serif.alpha = 190
            canvas.drawText(placeholder, textLeft, secondBaseline, serif)
        }

        serif.alpha = 255
    }

    /**
     * Splits [text] into at most two lines that fit [width], preferring a word
     * break past the halfway mark for Latin text; the second line is
     * ellipsized if the text still overflows.
     */
    private fun drawWrapped(
        canvas: Canvas,
        text: String,
        left: Float,
        firstBaseline: Float,
        secondBaseline: Float,
        width: Float,
        paint: Paint,
    ) {
        val count = breakIndex(text, paint, width)
        if (count >= text.length) {
            canvas.drawText(text, left, secondBaseline, paint)
            return
        }
        val head = text.substring(0, count).trimEnd()
        if (head.isNotEmpty()) canvas.drawText(head, left, firstBaseline, paint)
        drawEllipsized(canvas, text.substring(count).trimStart(), left, secondBaseline, width, paint)
    }

    private fun breakIndex(text: String, paint: Paint, width: Float): Int {
        if (paint.measureText(text) <= width) return text.length
        val fitted = paint.breakText(text, true, width, null)
        if (fitted <= 0) return 0
        val space = text.lastIndexOf(' ', fitted - 1)
        // Break at the last word boundary unless it would leave the first
        // line nearly empty; splitting a word reads worse than a short line.
        return if (space > fitted / 3 && space < text.length - 1) space else fitted
    }

    /** Draws [text] on one line, trimming it at a word or character and ending in an ellipsis. */
    private fun drawEllipsized(
        canvas: Canvas,
        text: String,
        left: Float,
        baseline: Float,
        width: Float,
        paint: Paint,
    ) {
        if (paint.measureText(text) <= width) {
            canvas.drawText(text, left, baseline, paint)
            return
        }
        val ellipsis = "…"
        val ellipsisWidth = paint.measureText(ellipsis)
        val fitted = paint.breakText(text, true, width - ellipsisWidth, null)
        if (fitted <= 0) {
            canvas.drawText(ellipsis, left, baseline, paint)
            return
        }
        var count = fitted
        val space = text.lastIndexOf(' ', count - 1)
        if (space > count / 2 && space < text.length - 1) count = space
        canvas.drawText(text.substring(0, count).trimEnd() + ellipsis, left, baseline, paint)
    }

    /** The minute sits flush with the plate's bottom-right corner. */
    private fun drawMinuteAt(
        canvas: Canvas,
        plot: RectF,
        glyph: FourierGlyph,
        theme: FaceTheme,
        style: ClockStyle,
        phase: Float,
        animate: Boolean,
    ) {
        if (glyph.contours.isEmpty()) return
        val cell = plot.width() / 8f
        val margin = cell * 0.55f
        val size = plot.width() * MINUTE_SCALE
        val glyphWidth = glyph.width * size
        val cx = plot.right - margin - glyphWidth / 2f
        val cy = plot.bottom - margin - size / 2f
        canvas.save()
        val inset = plot.width() * 0.015f
        canvas.clipRect(plot.left + inset, plot.top + inset, plot.right - inset, plot.bottom - inset)
        drawGlyphTrace(
            canvas = canvas,
            glyph = glyph,
            cx = cx,
            cy = cy,
            size = size,
            theme = theme,
            style = style,
            phase = phase,
            animate = animate,
            fourier = style.fourierMinute,
            ink = false,
        )
        canvas.restore()
    }

    private fun drawCompact(
        canvas: Canvas,
        width: Float,
        height: Float,
        time: LocalDateTime,
        style: ClockStyle,
        theme: FaceTheme,
        nowMs: Long,
        animate: Boolean,
    ) {
        val hour = if (style.use24Hour) time.hour else ((time.hour + 11) % 12) + 1
        val hourGlyph = glyph("%02d".format(Locale.US, hour), typeface)
        val minuteGlyph = glyph("%02d".format(Locale.US, time.minute), typeface)
        val dateText = "${time.monthValue}月${time.dayOfMonth}日"
        val weekday = WEEKDAYS[time.dayOfWeek.value - 1]
        val phase = phase(nowMs, time, animate)

        // The date is the widest line of the compact text column. If it would
        // run into the plate, the widget is taller than the row composition
        // allows, so the face stacks instead.
        val pad = height * 0.10f
        val plotSide = min(height - pad * 2f, width * 0.44f)
        val column = width - pad * 2f - plotSide
        serif.textSize = height * 0.13f
        if (serif.measureText(dateText) > column * 0.94f) {
            drawCompactColumn(
                canvas, width, height, time, style, theme,
                hourGlyph, minuteGlyph, dateText, weekday, phase, animate,
            )
        } else {
            drawCompactRow(
                canvas, width, height, time, style, theme,
                hourGlyph, minuteGlyph, dateText, weekday, phase, animate, pad, plotSide,
            )
        }
    }

    /** Wide compact widget: text column on the left, plate on the right. */
    private fun drawCompactRow(
        canvas: Canvas,
        width: Float,
        height: Float,
        time: LocalDateTime,
        style: ClockStyle,
        theme: FaceTheme,
        hourGlyph: FourierGlyph,
        minuteGlyph: FourierGlyph,
        dateText: String,
        weekday: String,
        phase: Float,
        animate: Boolean,
        pad: Float,
        plotSide: Float,
    ) {
        val plot = RectF(
            width - pad - plotSide,
            (height - plotSide) / 2f,
            width - pad,
            (height + plotSide) / 2f,
        )
        chrome.drawPlot(canvas, plot, theme)

        val hourSize = min(height * 0.30f, width * 0.15f)
        val hourWidth = hourGlyph.width * hourSize
        val hourCenter = height * 0.32f
        val hourCx = pad + hourWidth / 2f
        if (style.fourierHour) {
            drawGlyphTrace(
                canvas = canvas,
                glyph = hourGlyph,
                cx = hourCx,
                cy = hourCenter,
                size = hourSize,
                theme = theme,
                style = style,
                phase = phase,
                animate = animate,
                fourier = true,
                ink = true,
            )
        } else {
            drawInkGlyph(canvas, hourGlyph, hourCx, hourCenter, hourSize, theme)
        }

        serif.textAlign = Paint.Align.LEFT
        serif.textSize = hourSize * 0.34f
        serif.color = theme.inkMuted
        serif.alpha = 220
        canvas.drawText("时", pad + hourWidth + hourSize * 0.14f, hourCenter + hourSize * 0.12f, serif)

        serif.textSize = height * 0.13f
        serif.color = theme.ink
        serif.alpha = 235
        canvas.drawText(dateText, pad, height * 0.62f, serif)
        serif.textSize = height * 0.11f
        serif.color = theme.inkMuted
        serif.alpha = 210
        canvas.drawText(weekday, pad, height * 0.77f, serif)
        serif.alpha = 255

        chrome.drawShortFormula(canvas, pad, height * 0.91f, theme, height * 0.075f)

        canvas.save()
        val inset = plotSide * 0.03f
        canvas.clipRect(plot.left + inset, plot.top + inset, plot.right - inset, plot.bottom - inset)
        drawGlyphTrace(
            canvas = canvas,
            glyph = minuteGlyph,
            cx = plot.centerX(),
            cy = plot.centerY(),
            size = plotSide * 0.56f,
            theme = theme,
            style = style,
            phase = phase,
            animate = animate,
            fourier = style.fourierMinute,
            ink = false,
        )
        canvas.restore()
    }

    /**
     * Tall compact widget: the hour heads the plate, the date, weekday and
     * formula sit under it. The plate takes whatever square fits between the
     * header and the footer, so nothing ever shares a column.
     */
    private fun drawCompactColumn(
        canvas: Canvas,
        width: Float,
        height: Float,
        time: LocalDateTime,
        style: ClockStyle,
        theme: FaceTheme,
        hourGlyph: FourierGlyph,
        minuteGlyph: FourierGlyph,
        dateText: String,
        weekday: String,
        phase: Float,
        animate: Boolean,
    ) {
        val pad = width * 0.07f
        val hourSize = min(width * 0.16f, height * 0.10f)
        val suffixSize = hourSize * 0.34f
        val suffix = "时"

        serif.textAlign = Paint.Align.LEFT
        serif.textSize = suffixSize
        val suffixWidth = serif.measureText(suffix)
        val hourWidth = hourGlyph.width * hourSize
        val gap = hourSize * 0.14f
        val headerLeft = (width - hourWidth - gap - suffixWidth) / 2f
        val headerCy = pad + hourSize * 0.55f
        if (style.fourierHour) {
            drawGlyphTrace(
                canvas = canvas,
                glyph = hourGlyph,
                cx = headerLeft + hourWidth / 2f,
                cy = headerCy,
                size = hourSize,
                theme = theme,
                style = style,
                phase = phase,
                animate = animate,
                fourier = true,
                ink = true,
            )
        } else {
            drawInkGlyph(canvas, hourGlyph, headerLeft + hourWidth / 2f, headerCy, hourSize, theme)
        }
        serif.color = theme.inkMuted
        serif.alpha = 220
        canvas.drawText(
            suffix,
            headerLeft + hourWidth + gap,
            headerCy + hourSize * 0.12f,
            serif,
        )

        // Footer baselines are measured up from the bottom edge.
        val dateSize = width * 0.060f
        val weekdaySize = width * 0.050f
        val formulaSize = width * 0.045f
        val formulaBaseline = height - pad
        val weekdayBaseline = formulaBaseline - formulaSize * 1.25f
        val dateBaseline = weekdayBaseline - weekdaySize * 1.30f
        val footerTop = dateBaseline - dateSize * 1.10f

        val top = pad + hourSize * 1.15f
        val band = (footerTop - top).coerceAtLeast(width * 0.30f)
        val side = min(width - pad * 2f, band)
        val plotTop = top + ((footerTop - top) - side).coerceAtLeast(0f) / 2f
        val plotLeft = (width - side) / 2f
        val plot = RectF(plotLeft, plotTop, plotLeft + side, plotTop + side)
        chrome.drawPlot(canvas, plot, theme)

        canvas.save()
        val inset = side * 0.03f
        canvas.clipRect(plot.left + inset, plot.top + inset, plot.right - inset, plot.bottom - inset)
        drawGlyphTrace(
            canvas = canvas,
            glyph = minuteGlyph,
            cx = plot.centerX(),
            cy = plot.centerY(),
            size = side * 0.56f,
            theme = theme,
            style = style,
            phase = phase,
            animate = animate,
            fourier = style.fourierMinute,
            ink = false,
        )
        canvas.restore()

        serif.textAlign = Paint.Align.CENTER
        serif.textSize = dateSize
        serif.color = theme.ink
        serif.alpha = 235
        canvas.drawText(dateText, width / 2f, dateBaseline, serif)
        serif.textSize = weekdaySize
        serif.color = theme.inkMuted
        serif.alpha = 210
        canvas.drawText(weekday, width / 2f, weekdayBaseline, serif)
        serif.textAlign = Paint.Align.LEFT
        serif.alpha = 255

        val formulaWidth = chrome.shortFormulaWidth(formulaSize)
        chrome.drawShortFormula(canvas, (width - formulaWidth) / 2f, formulaBaseline, theme, formulaSize)
    }

    /**
     * One stretch of the pen stroke, with its share of the trace resolved once
     * per glyph: [contour] is null for the lifted travel between loops. The
     * reconstructed outline is the expensive part — 160 samples of 97 harmonics
     * — and it never changes for a given glyph, so [fullPath] is built once and
     * reused on every frame instead of riding along with the draw.
     */
    private class TraceSpan(
        val contour: FourierContour?,
        val shift: Float,
        val from: Float,
        val to: Float,
        val fullPath: Path?,
    )

    private class TraceGeometry(
        val ordered: List<FourierContour>,
        val spans: List<TraceSpan>,
    )

    /**
     * Draws a glyph either as the raw sampled outline or as the pen trace of
     * its Fourier reconstruction. [ink] keeps the hour in the ink colour with
     * no warm glow; the minute uses the palette gradient and the signal glow.
     * The minute's pen and chain carry the warm signal; the ink hour's stay in
     * ink so the plate keeps a single warm accent.
     */
    private fun drawGlyphTrace(
        canvas: Canvas,
        glyph: FourierGlyph,
        cx: Float,
        cy: Float,
        size: Float,
        theme: FaceTheme,
        style: ClockStyle,
        phase: Float,
        animate: Boolean,
        fourier: Boolean,
        ink: Boolean,
    ) {
        if (glyph.contours.isEmpty()) return
        // Keep the plotted line at least ~1.7 px wide on any surface size; the
        // ink hour is a shade lighter than the gradient minute.
        val line = if (ink) max(BASE * 0.9f, 2.6f / size) else max(BASE, 1.7f / size)

        if (!fourier) {
            // Fourier off: the sampled outline itself, with no pen and no chain.
            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(size, size)
            stroke.strokeWidth = line
            if (ink) {
                stroke.shader = null
                stroke.color = theme.ink
                stroke.alpha = 235
            } else {
                stroke.shader = gradient(theme)
                stroke.alpha = 255
            }
            for (contour in glyph.contours.sortedByDescending { it.length }) {
                canvas.drawPath(contour.path, stroke)
            }
            stroke.shader = null
            canvas.restore()
            return
        }

        // The trace plan — loop order, lift travel, and the reconstructed
        // outline of each loop — is resolved once per glyph and reused on
        // every frame; only the share of the stroke drawn moves with time.
        val geometry = trace(glyph)
        val progress = if (animate) phase else 1f
        // A faint full path stays legible even on a surface that stops
        // refreshing mid-draw; the wet stroke is what the pen adds.
        val baseAlpha = if (animate) (165f + 90f * phase).toInt().coerceIn(0, 255) else 255

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(size, size)

        stroke.strokeWidth = line
        if (ink) {
            stroke.shader = null
            stroke.color = theme.ink
        } else {
            stroke.shader = gradient(theme)
        }
        stroke.alpha = baseAlpha
        for (contour in geometry.ordered) canvas.drawPath(contour.path, stroke)
        stroke.shader = null

        wet.clear()
        var active: FourierContour? = null
        var activeT = 0f
        var tipX = 0f
        var tipY = 0f
        var tipOn = false
        for (span in geometry.spans) {
            val local = ((progress - span.from) / (span.to - span.from)).coerceIn(0f, 1f)
            val running = progress < span.to
            val contour = span.contour
            if (contour != null) {
                if (local > 0.0005f) {
                    wet += if (local >= 1f) {
                        span.fullPath!!
                    } else {
                        // At most one span is partial per frame, so a single
                        // scratch path serves every glyph.
                        partialPath(contour, local, span.shift, wetScratch)
                    }
                }
                val point = contourPoint(contour, span.shift + local)
                tipX = point[0]
                tipY = point[1]
                tipOn = true
                if (running) {
                    active = contour
                    activeT = span.shift + local
                }
            } else {
                // Pen lifted between loops: the travel takes time, leaves no ink.
                tipOn = false
                if (running) active = null
            }
            if (running) break
        }

        // The minute's halo is the face's signal; the ink hour stays pure ink
        // unless a sleeve gives it a second colour to glow in.
        val halo = if (ink) theme.signalAlt else theme.signal
        if (halo != null && wet.isNotEmpty() && style.glow > 0.01f) {
            val outer = if (ink) 30f else 58f
            val inner = if (ink) 64f else 120f
            stroke.color = halo
            stroke.alpha = (outer * style.glow).toInt().coerceIn(0, 255)
            stroke.strokeWidth = line * 5.5f
            for (path in wet) canvas.drawPath(path, stroke)
            stroke.alpha = (inner * style.glow).toInt().coerceIn(0, 255)
            stroke.strokeWidth = line * 2.2f
            for (path in wet) canvas.drawPath(path, stroke)
        }
        if (wet.isNotEmpty()) {
            if (ink) {
                stroke.shader = null
                stroke.color = theme.ink
            } else {
                stroke.shader = gradient(theme)
            }
            stroke.alpha = 255
            stroke.strokeWidth = line
            for (path in wet) canvas.drawPath(path, stroke)
            stroke.shader = null
        }

        if (style.showEpicycles && active != null) {
            drawChain(canvas, active, activeT, theme, style.glow, ink)
        }

        if (tipOn) {
            fill.color = if (ink) theme.ink else theme.signal
            fill.alpha = 45
            canvas.drawCircle(tipX, tipY, BASE * 4.6f, fill)
            fill.alpha = 235
            canvas.drawCircle(tipX, tipY, BASE * 1.9f, fill)
        }

        fill.alpha = 255
        canvas.restore()
    }

    private fun drawChain(
        canvas: Canvas,
        contour: FourierContour,
        t: Float,
        theme: FaceTheme,
        glow: Float,
        ink: Boolean,
    ) {
        stroke.shader = null
        stroke.color = if (ink) theme.inkMuted else theme.signal
        stroke.strokeWidth = 0.0035f
        var x = 0f
        var y = 0f
        var drawn = 0
        var lastX = 0f
        var lastY = 0f
        // The first circles are the readable part of the chain, but every
        // harmonic still moves the tip so it lands exactly under the pen.
        for (harmonic in contour.harmonics) {
            val angle = (2.0 * PI * harmonic.freq * t).toFloat()
            val c = cos(angle)
            val s = sin(angle)
            val nx = x + harmonic.re * c - harmonic.im * s
            val ny = y + harmonic.re * s + harmonic.im * c
            if (drawn < 9) {
                stroke.alpha = (90f * glow).toInt().coerceIn(0, 255)
                if (harmonic.amplitude > 0.002f) {
                    canvas.drawCircle(x, y, harmonic.amplitude, stroke)
                }
                stroke.alpha = (62f * glow).toInt().coerceIn(0, 255)
                canvas.drawLine(x, y, nx, ny, stroke)
                lastX = nx
                lastY = ny
                drawn++
            }
            x = nx
            y = ny
        }
        if (drawn > 0 && (x != lastX || y != lastY)) {
            stroke.alpha = (50f * glow).toInt().coerceIn(0, 255)
            canvas.drawLine(lastX, lastY, x, y, stroke)
        }
        stroke.alpha = 255
    }

    private fun drawInkGlyph(
        canvas: Canvas,
        glyph: FourierGlyph,
        cx: Float,
        cy: Float,
        size: Float,
        theme: FaceTheme,
    ) {
        if (glyph.contours.isEmpty()) return
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(size, size)
        stroke.shader = null
        stroke.color = theme.ink
        stroke.alpha = 235
        stroke.strokeWidth = max(BASE * 0.9f, 2.6f / size)
        for (contour in glyph.contours) canvas.drawPath(contour.path, stroke)
        canvas.restore()
    }

    /**
     * Progress through the current minute, anchored to the wall clock: 0 at
     * :00, 1 at :59.999, so one glyph finishes exactly as the next begins.
     */
    private fun phase(nowMs: Long, time: LocalDateTime, animate: Boolean): Float {
        if (!animate) return 1f
        val minuteKey = time.hour * 60 + time.minute
        if (minuteKey != lastMinute) {
            lastMinute = minuteKey
            val intoMinute = time.second * 1000L + time.nano / 1_000_000L
            minuteChangedAt = nowMs - intoMinute
        }
        return ((nowMs - minuteChangedAt).toFloat() / TRACE_MS).coerceIn(0f, 1f)
    }

    /**
     * Progress through the current hour, anchored to the wall clock: 0 at
     * hh:00, 1 at hh:59:59.999, so the hour figure completes exactly as the
     * next hour begins — the minute figure's rhythm one unit up.
     */
    private fun hourPhase(nowMs: Long, time: LocalDateTime, animate: Boolean): Float {
        if (!animate) return 1f
        val hourKey = time.toLocalDate().toEpochDay() * 24L + time.hour
        if (hourKey != lastHour) {
            lastHour = hourKey
            val intoHour = time.minute * 60_000L + time.second * 1000L + time.nano / 1_000_000L
            hourChangedAt = nowMs - intoHour
        }
        return ((nowMs - hourChangedAt).toFloat() / HOUR_TRACE_MS).coerceIn(0f, 1f)
    }

    private fun gradient(theme: FaceTheme): LinearGradient {
        val key = (theme.glyphStart.toLong() shl 32) or (theme.glyphEnd.toLong() and 0xFFFFFFFFL)
        return gradients.getOrPut(key) {
            LinearGradient(
                -0.62f,
                -0.55f,
                0.62f,
                0.55f,
                theme.glyphStart,
                theme.glyphEnd,
                Shader.TileMode.CLAMP,
            )
        }
    }

    private companion object {
        private const val BASE = 0.009f
        private const val TRACE_MS = 60_000f

        /** The hour pen's pass: one figure per hour, closing on the hour. */
        private const val HOUR_TRACE_MS = 3_600_000f
        private const val MINUTE_SCALE = 0.40f

        /** Two type steps below the minute: 0.34 against the minute's 0.40. */
        private const val HOUR_SCALE = 0.34f
        private const val TRAVEL_WEIGHT = 0.55f

        /**
         * Landscape: the plate, gutter and instrument column are centred as
         * one spread on the paper. The column keeps a fixed share of the
         * width, capped so its type never outgrows the plate, and must stay
         * at least this fraction of the height; squarer screens fall back to
         * the portrait stack.
         */
        private const val LANDSCAPE_PAD = 0.060f
        private const val LANDSCAPE_GUTTER = 0.045f
        private const val LANDSCAPE_COLUMN = 0.400f
        private const val LANDSCAPE_COLUMN_MIN = 0.55f

        /** The column's type scale never exceeds this fraction of the height. */
        private const val LANDSCAPE_UNIT_MAX = 0.95f

        /** The timer's sub-column at the chart's right, as fractions of the unit. */
        private const val TIMER_WIDTH = 0.240f
        private const val TIMER_GAP = 0.040f

        // Live block type scale, as fractions of the plate side, so the
        // instruments keep their proportion to the drawing in either
        // orientation. The heights above are the drawing code's own sums.
        private const val POMODORO_LABEL = 0.034f
        private const val POMODORO_TIME = 0.070f
        private const val POMODORO_RULE_GAP = 0.030f
        private const val LYRIC_TRACK = 0.032f
        private const val LYRIC_GAP = 0.030f
        private const val LYRIC_CURRENT = 0.062f
        private const val LYRIC_LINE_HEIGHT = 1.30f
        private const val LYRIC_RULE_GAP = 0.020f
        private const val LYRIC_NEXT = 0.042f
        private const val LYRIC_NEXT_HEIGHT = 1.4f

        /** The translated line, set under the current line while the track has one. */
        private const val LYRIC_TRANSLATION = 0.044f
        private const val LYRIC_TRANSLATION_HEIGHT = 1.35f
        private const val LYRIC_TRANSLATION_GAP = 0.014f

        /** The album sleeve is this square fraction of the unit, beside the words. */
        private const val LYRIC_COVER = 0.34f
        private const val LYRIC_COVER_GAP = 0.045f

        private val WEEKDAYS = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

        // Keyed by face as well as text: a glyph built from a fallback face
        // must not be served to a renderer that has the real face.
        private val glyphCache = HashMap<Typeface, HashMap<String, FourierGlyph>>()
        private val traceCache = HashMap<FourierGlyph, TraceGeometry>()

        @Synchronized
        fun glyph(text: String, typeface: Typeface): FourierGlyph =
            glyphCache.getOrPut(typeface) { HashMap() }
                .getOrPut(text) { FourierGlyphFactory.build(text, typeface) }

        /**
         * The pen's plan for a glyph: which loop it draws in which order, where
         * each lift starts, and the reconstructed outline of every loop. Built
         * once per glyph; a frame only slices it by time.
         */
        @Synchronized
        fun trace(glyph: FourierGlyph): TraceGeometry =
            traceCache.getOrPut(glyph) { buildTrace(glyph) }

        private fun buildTrace(glyph: FourierGlyph): TraceGeometry {
            // Longest first — the main figure, then its counters.
            val ordered = glyph.contours.sortedByDescending { it.length }
            class Leg(val contour: FourierContour?, val shift: Float, val weight: Float)
            val legs = ArrayList<Leg>(ordered.size * 2)
            var prevEnd: FloatArray? = null
            for (contour in ordered) {
                // Start each loop at the point nearest the pen so the lift is short.
                val shift = if (prevEnd == null) 0f else nearestShift(contour, prevEnd)
                val start = contourPoint(contour, shift)
                if (prevEnd != null) {
                    val distance = hypot(start[0] - prevEnd[0], start[1] - prevEnd[1])
                    if (distance > 0.015f) {
                        legs += Leg(null, 0f, distance * TRAVEL_WEIGHT)
                    }
                }
                legs += Leg(contour, shift, contour.length)
                prevEnd = start
            }
            val total = legs.fold(0f) { sum, leg -> sum + leg.weight }.coerceAtLeast(1e-5f)
            val spans = ArrayList<TraceSpan>(legs.size)
            var start = 0f
            for (leg in legs) {
                val from = start / total
                start += leg.weight
                spans += TraceSpan(
                    contour = leg.contour,
                    shift = leg.shift,
                    from = from,
                    to = start / total,
                    fullPath = leg.contour?.let { partialPath(it, 1f, leg.shift) },
                )
            }
            return TraceGeometry(ordered, spans)
        }

        private fun partialPath(
            contour: FourierContour,
            tMax: Float,
            shift: Float = 0f,
            into: Path = Path(),
        ): Path {
            val steps = (160f * tMax).toInt().coerceAtLeast(8)
            val path = into
            path.reset()
            for (i in 0..steps) {
                val t = shift + tMax * i / steps
                var x = 0f
                var y = 0f
                for (h in contour.harmonics) {
                    val angle = (2.0 * PI * h.freq * t).toFloat()
                    val c = cos(angle)
                    val s = sin(angle)
                    x += h.re * c - h.im * s
                    y += h.re * s + h.im * c
                }
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            return path
        }

        private fun contourPoint(contour: FourierContour, t: Float): FloatArray {
            var x = 0f
            var y = 0f
            for (h in contour.harmonics) {
                val angle = (2.0 * PI * h.freq * t).toFloat()
                val c = cos(angle)
                val s = sin(angle)
                x += h.re * c - h.im * s
                y += h.re * s + h.im * c
            }
            return floatArrayOf(x, y)
        }

        /** The parameter where a contour passes closest to [target]. */
        private fun nearestShift(contour: FourierContour, target: FloatArray): Float {
            var best = 0f
            var bestDistance = Float.MAX_VALUE
            for (i in 0 until 48) {
                val t = i / 48f
                val point = contourPoint(contour, t)
                val dx = point[0] - target[0]
                val dy = point[1] - target[1]
                val distance = dx * dx + dy * dy
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = t
                }
            }
            return best
        }
    }
}
