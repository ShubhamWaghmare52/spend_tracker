package com.shubham.spendtracker.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.shubham.spendtracker.MainActivity
import com.shubham.spendtracker.R
import com.shubham.spendtracker.data.AppSettings
import com.shubham.spendtracker.data.DailyLimit
import com.shubham.spendtracker.spendApp
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** The 2×2 home screen widget: this week's total with a bar for each day, Sunday first. */
class SpendWeekWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        context.spendApp.appScope.launch {
            try {
                refresh(context)
            } finally {
                pending.finish()
            }
        }
    }

    // Resizing the widget: redraw the bars at the new size instead of stretching the old picture.
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        val pending = goAsync()
        context.spendApp.appScope.launch {
            try {
                refresh(context)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val DAY_LETTERS = listOf("S", "M", "T", "W", "T", "F", "S")

        /** Called from [SpendWidget.refresh], so every place that updates widgets updates this one too. */
        suspend fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SpendWeekWidget::class.java))
            if (ids.isEmpty()) return
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val sunday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
            val todayIdx = today.dayOfWeek.value % 7 // Sunday = 0
            val repo = context.spendApp.repository
            val sundayStart = sunday.atStartOfDay(zone).toInstant().toEpochMilli()
            val perDay = LongArray(WeekContent.DAYS)
            for (t in repo.debitsSince(sundayStart)) {
                val day = java.time.Instant.ofEpochMilli(t.timestamp).atZone(zone).toLocalDate()
                val idx = java.time.temporal.ChronoUnit.DAYS.between(sunday, day).toInt()
                if (idx in 0..todayIdx) perDay[idx] += t.amountPaise
            }
            val daySpent = perDay.toList()
            val settings = AppSettings.current(context)
            val content = WeekContent.of(
                daySpent,
                today = todayIdx,
                limitPaise = DailyLimit.limit(context).value,
                appLock = settings.appLock,
                hideAmounts = settings.hideAmounts,
            )
            // Each placed widget can be a different size, so each gets bars drawn to fit it.
            for (id in ids) manager.updateAppWidget(id, build(context, content, sizeDp(manager.getAppWidgetOptions(id))))
        }

        /**
         * The widget's size in dp as the launcher reports it. In portrait a cell is narrow and tall,
         * so that's the minimum width and maximum height; 0 when the launcher hasn't said.
         */
        private fun sizeDp(options: Bundle): Pair<Int, Int> =
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) to options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)

        // Room the card's padding and text lines take, in dp (see widget_week.xml).
        private const val PADDING = 28
        private const val HEADER = 46 // "Spent this week" and the amount
        private const val DETAIL = 22 // "Today …" and the gap above it
        private const val MIN_BARS = 18

        private fun build(context: Context, content: WeekContent, size: Pair<Int, Int>): RemoteViews {
            val (widthDp, heightDp) = size.let { (w, h) -> (if (w > 0) w else 150) to (if (h > 0) h else 150) }
            // A short widget drops the "Today" line first, so the bars keep enough height to read.
            var barsDp = heightDp - PADDING - HEADER - DETAIL
            val showDetail = barsDp >= MIN_BARS + 12
            if (!showDetail) barsDp += DETAIL
            val showBars = barsDp >= MIN_BARS
            val open = PendingIntent.getActivity(
                context, 1, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            )
            return RemoteViews(context.packageName, R.layout.widget_week).apply {
                setTextViewText(R.id.week_amount, content.amount)
                setTextViewText(R.id.week_detail, content.detail)
                setViewVisibility(R.id.week_detail, if (showDetail) View.VISIBLE else View.GONE)
                if (showBars) {
                    setViewVisibility(R.id.week_bars, View.VISIBLE)
                    setImageViewBitmap(R.id.week_bars, bars(context, content, widthDp - PADDING, barsDp))
                } else {
                    setViewVisibility(R.id.week_bars, View.GONE)
                }
                setOnClickPendingIntent(android.R.id.background, open)
                setInt(android.R.id.background, "setBackgroundResource", SpendWidget.background(context))
            }
        }

        /** Seven rounded bars over the day letters; today's in the limit colour, the rest quieter. */
        /** Drawn at the exact pixel size it's shown at, so it's sharp at any widget size. */
        private fun bars(context: Context, content: WeekContent, widthDp: Int, heightDp: Int): Bitmap {
            val d = context.resources.displayMetrics.density
            val w = (widthDp.coerceAtLeast(60) * d).toInt()
            val h = (heightDp * d).toInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val big = heightDp >= 110
            val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = (if (big) 12 else 10) * d
                textAlign = Paint.Align.CENTER
            }
            val amounts = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 10 * d
                textAlign = Paint.Align.CENTER
            }
            // Day letters only when there's room for them as well as the bars; amounts only on a big widget.
            val showLetters = heightDp >= 40
            val showAmounts = big && content.labels.any { it.isNotEmpty() }
            val labelRoom = if (showLetters) (if (big) 20 else 15) * d else 0f
            val amountRoom = if (showAmounts) 16 * d else 0f
            val barArea = h - labelRoom
            val barTop = amountRoom
            val slot = w / WeekContent.DAYS.toFloat()
            // Wider bars on a bigger widget, but never blocks.
            val barWidth = (slot * 0.55f).coerceAtMost((if (big) 26 else 14) * d)
            val minBar = 3 * d
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            for (i in 0 until WeekContent.DAYS) {
                val cx = slot * i + slot / 2
                val isToday = i == content.today
                val level = content.levels[i]
                paint.color = when {
                    isToday -> SpendWidget.levelColor(level)
                    i > content.today -> Color.argb(40, 255, 255, 255)
                    level == DailyLimit.Level.OVER -> Color.argb(170, 0xFF, 0x8A, 0x80)
                    else -> Color.argb(140, 255, 255, 255)
                }
                val barH = (content.bars[i] * (barArea - barTop)).coerceAtLeast(minBar)
                val corner = (barWidth / 2).coerceAtMost(8 * d)
                canvas.drawRoundRect(RectF(cx - barWidth / 2, barArea - barH, cx + barWidth / 2, barArea), corner, corner, paint)
                if (showAmounts && content.labels[i].isNotEmpty()) {
                    amounts.color = if (isToday) Color.WHITE else Color.argb(190, 255, 255, 255)
                    canvas.drawText(content.labels[i], cx, barArea - barH - 4 * d, amounts)
                }
                if (showLetters) {
                    letters.color = if (isToday) Color.WHITE else Color.argb(150, 255, 255, 255)
                    letters.isFakeBoldText = isToday
                    canvas.drawText(DAY_LETTERS[i], cx, h - 2 * d, letters)
                }
            }
            return bmp
        }
    }
}
