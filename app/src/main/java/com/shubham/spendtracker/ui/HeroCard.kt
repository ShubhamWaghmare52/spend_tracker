package com.shubham.spendtracker.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.shubham.spendtracker.data.DailyLimit
import kotlin.math.abs

private val OnBrand = Color.White
private val OnBrandMuted = Color.White.copy(alpha = 0.72f)

/**
 * The Overview's focal point, in the same indigo gradient and mint ring as the launcher icon, splash
 * and widget; the card itself turns amber near the limit and red over it, so it reads at a glance. The ring is the period's spend against the daily limit scaled to that
 * period ([ringLimit]); on Week and Month a tick at [ringPace] marks where spending at the daily limit would be by now.
 */
@Composable
fun HeroCard(
    label: String,
    spent: Long,
    previous: Long,
    previousNoun: String,
    payments: Int,
    received: Long,
    limitPeriod: Period,
    ringLimit: Long,
    ringPace: Float?,
    fill: () -> Float,
    onEditLimit: () -> Unit,
    amountsHidden: Boolean,
    onToggleHidden: () -> Unit,
) {
    val level = DailyLimit.level(spent, ringLimit)
    val (from, to) = when (level) {
        DailyLimit.Level.OK -> BrandGradientStart to BrandGradientEnd
        DailyLimit.Level.NEAR -> NearGradientStart to NearGradientEnd
        DailyLimit.Level.OVER -> OverGradientStart to OverGradientEnd
    }
    val start by animateColorAsState(from, tween(400), label = "heroStart")
    val end by animateColorAsState(to, tween(400), label = "heroEnd")
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(listOf(start, end))),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = MaterialTheme.typography.labelLarge, color = OnBrandMuted)
                    Spacer(Modifier.width(6.dp))
                    EyeToggle(amountsHidden, onToggleHidden)
                }
                CountUpRupees(
                    spent,
                    MaterialTheme.typography.displaySmall.copy(color = OnBrand),
                    FontWeight.SemiBold,
                )
                Spacer(Modifier.height(10.dp))
                if (previous > 0 || spent > 0) {
                    val diff = spent - previous
                    val up = diff > 0
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (diff == 0L) "=" else (if (up) "▲ " else "▼ ") + formatRupeesShort(abs(diff)),
                            Modifier
                                .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                            color = if (up) BrandCoral else BrandMint,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            if (diff == 0L) "same as $previousNoun" else "${if (up) "more" else "less"} than $previousNoun",
                            color = OnBrandMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    "$payments ${if (payments == 1) "payment" else "payments"} · ${formatRupeesShort(received)} received",
                    color = OnBrandMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.width(16.dp))
            LimitRing(spent, ringLimit, ringPace, limitPeriod, fill, onEditLimit)
        }
    }
}

@Composable
private fun LimitRing(spent: Long, limit: Long, pace: Float?, period: Period, fill: () -> Float, onClick: () -> Unit) {
    val level = DailyLimit.level(spent, limit)
    val arc = when (level) {
        DailyLimit.Level.OK -> BrandMint
        DailyLimit.Level.NEAR -> BrandAmber
        DailyLimit.Level.OVER -> BrandCoral
    }
    val target = if (limit > 0) (spent.toFloat() / limit).coerceIn(0f, 1f) else 0f
    val spoken = if (limit > 0) {
        val left = limit - spent
        "${formatRupeesShort(spent)} spent of a ${formatRupeesShort(limit)} limit, " +
            if (left >= 0) "${formatRupeesShort(left)} left" else "${formatRupeesShort(-left)} over"
    } else {
        "No spending limit set"
    }
    Column(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = if (limit > 0) "Change limit" else "Set a limit", onClick = onClick)
            .clearAndSetSemantics { contentDescription = spoken; role = Role.Button }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(92.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(92.dp)) {
                val stroke = 9.dp.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(Color.White.copy(alpha = 0.18f), 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
                val sweep = 360f * target * fill()
                if (sweep > 0f) {
                    drawArc(arc, -90f, sweep, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                }
                if (limit > 0 && pace != null && pace < 1f) {
                    // Pace tick across the track, a little past both edges so it reads over the arc.
                    val angle = Math.toRadians(-90.0 + 360.0 * pace)
                    val dir = Offset(kotlin.math.cos(angle).toFloat(), kotlin.math.sin(angle).toFloat())
                    val c = Offset(size.width / 2, size.height / 2)
                    val r = (size.width - stroke) / 2
                    val half = stroke / 2 + 2.dp.toPx()
                    drawLine(OnBrand, c + dir * (r - half), c + dir * (r + half), 2.5.dp.toPx(), StrokeCap.Round)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (limit > 0) {
                    val over = level == DailyLimit.Level.OVER
                    Text(
                        formatRupeesShort(if (spent > limit) spent - limit else limit - spent),
                        color = if (over) BrandCoral else OnBrand,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(if (spent > limit) "over" else "left", color = OnBrandMuted, style = MaterialTheme.typography.labelSmall)
                } else {
                    Text(
                        "Set\nlimit",
                        color = OnBrand,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (limit > 0) {
                "of ${formatRupeesShort(limit)} " + when (period) {
                    Period.TODAY -> "today"
                    Period.WEEK -> "this week"
                    Period.MONTH -> "this month"
                }
            } else {
                "Daily limit"
            },
            color = OnBrandMuted,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** Privacy-mode switch drawn to match the card (core icons have no eye glyph). */
@Composable
internal fun EyeToggle(hidden: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .minimumInteractiveComponentSize() // 48dp tap target around the small glyph
            .clip(RoundedCornerShape(50))
            .clickable(onClickLabel = if (hidden) "Show amounts" else "Hide amounts", onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = if (hidden) "Show amounts" else "Hide amounts"
                role = Role.Button
            }
            .padding(6.dp),
    ) {
        Canvas(Modifier.size(18.dp)) {
            val w = size.width
            val h = size.height
            val stroke = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
            val eye = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.05f, h * 0.5f)
                quadraticTo(w * 0.5f, h * 0.02f, w * 0.95f, h * 0.5f)
                quadraticTo(w * 0.5f, h * 0.98f, w * 0.05f, h * 0.5f)
                close()
            }
            drawPath(eye, OnBrandMuted, style = stroke)
            drawCircle(OnBrandMuted, radius = w * 0.14f, center = Offset(w / 2, h / 2))
            if (hidden) drawLine(OnBrandMuted, Offset(w * 0.12f, h * 0.12f), Offset(w * 0.88f, h * 0.88f), stroke.width, StrokeCap.Round)
        }
    }
}
