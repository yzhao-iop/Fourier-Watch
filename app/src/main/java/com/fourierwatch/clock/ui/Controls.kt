package com.fourierwatch.clock.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fourierwatch.clock.render.Palette
import com.fourierwatch.clock.settings.ThemeMode

/** Flat section: a hairline, a serif heading, then content. No card stack. */
@Composable
fun PlotSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalFourierColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 26.dp),
    ) {
        HorizontalDivider(color = colors.rule, thickness = 1.dp)
        Spacer(Modifier.height(18.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = colors.ink,
        )
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
fun FourierSwitch(checked: Boolean) {
    val colors = LocalFourierColors.current
    val offset by animateDpAsState(
        targetValue = if (checked) 20.dp else 2.dp,
        animationSpec = tween(150),
        label = "switch",
    )
    Box(
        modifier = Modifier
            .size(width = 44.dp, height = 26.dp)
            .clip(RoundedCornerShape(50))
            .background(if (checked) colors.ink else colors.rule.copy(alpha = 0.55f)),
    ) {
        Box(
            modifier = Modifier
                .offset(x = offset, y = 2.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(if (checked) colors.background else colors.surface)
                .border(1.dp, if (checked) Color.Transparent else colors.rule, CircleShape),
        )
    }
}

@Composable
fun ToggleRow(
    label: String,
    hint: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalFourierColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink,
            )
            if (hint != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkMuted,
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        FourierSwitch(checked)
    }
}

@Composable
fun RowRule() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 2.dp),
        color = LocalFourierColors.current.rule,
        thickness = 1.dp,
    )
}

@Composable
fun ThemeModeControl(selected: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    val colors = LocalFourierColors.current
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, colors.rule, shape)
            .padding(3.dp),
    ) {
        ThemeMode.entries.forEach { mode ->
            val active = mode == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (active) colors.ink else Color.Transparent)
                    .clickable { onSelect(mode) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = mode.label,
                    fontSize = 12.sp,
                    color = if (active) colors.background else colors.inkMuted,
                )
            }
        }
    }
}

@Composable
fun PaletteSwatches(selected: Palette, dark: Boolean, onSelect: (Palette) -> Unit) {
    val colors = LocalFourierColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Palette.entries.forEach { palette ->
            val active = palette == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clickable { onSelect(palette) },
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(palette.start(dark)), Color(palette.end(dark))),
                            ),
                        )
                        .border(
                            width = if (active) 2.dp else 1.dp,
                            color = if (active) colors.ink else colors.rule,
                            shape = RoundedCornerShape(6.dp),
                        ),
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = palette.label,
                    fontSize = 11.sp,
                    color = if (active) colors.ink else colors.inkMuted,
                )
            }
        }
    }
}

@Composable
fun LogoMark(modifier: Modifier = Modifier) {
    val colors = LocalFourierColors.current
    Canvas(modifier) {
        val c = center
        val radius = size.minDimension / 2f
        drawCircle(
            color = colors.inkMuted.copy(alpha = 0.55f),
            radius = radius * 0.9f,
            style = Stroke(width = 1.dp.toPx()),
        )
        drawCircle(
            color = colors.signal,
            radius = radius * 0.40f,
            style = Stroke(width = 1.2.dp.toPx()),
        )
        drawLine(
            color = colors.signal,
            start = c,
            end = Offset(c.x + radius * 0.9f, c.y),
            strokeWidth = 1.dp.toPx(),
        )
        drawCircle(
            color = colors.signal,
            radius = 2.4.dp.toPx(),
            center = Offset(c.x + radius * 0.9f, c.y),
        )
        drawCircle(color = colors.ink, radius = 1.7.dp.toPx(), center = c)
    }
}

@Composable
fun FormulaFooter() {
    val colors = LocalFourierColors.current
    val formula = buildAnnotatedString {
        withStyle(
            SpanStyle(
                fontFamily = FontFamily.Serif,
                fontStyle = FontStyle.Italic,
                fontSize = 16.sp,
                color = colors.inkMuted,
            ),
        ) {
            append("z(t) = Σ c")
            withStyle(
                SpanStyle(fontSize = 10.sp, baselineShift = BaselineShift.Subscript),
            ) { append("k") }
            append(" e")
            withStyle(
                SpanStyle(fontSize = 10.sp, baselineShift = BaselineShift.Superscript),
            ) { append("i2πkt") }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 26.dp),
    ) {
        HorizontalDivider(color = colors.rule, thickness = 1.dp)
        Spacer(Modifier.height(16.dp))
        Text(text = formula)
        Spacer(Modifier.height(6.dp))
        Text(
            text = "每个轮廓保留 97 个系数，笔尖每 60 秒重绘一次。",
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
        )
        Spacer(Modifier.height(28.dp))
    }
}
