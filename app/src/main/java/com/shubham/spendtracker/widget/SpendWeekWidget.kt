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
            val repo = context.spendApp.repository
            // Spending since the start of each day, then the differences give each day's own total.
            val since = (0..WeekContent.DAYS).map { i ->
                val day = sunday.plusDays(i.toLong())
                if (day.isAfter(today)) 0L else repo.spentSince(day.atStartOfDay(zone).toInstant().toEpochMilli())
            }
            val daySpent = (0 until WeekContent.DAYS).map { i -> (since[i] - since[i + 1]).coerceAtLeast(0) }
            val settings = AppSettings.current(context)
            val content = WeekContent.of(
                daySpent,
                today = (today.dayOfWeek.value % 7), // Sunday = 0
                limitPaise = DailyLimit.limit(context).value,
                appLock = settings.appLock,
                hideAmounts = settings.hideAmounts,
            )
            manager.updateAppWidget(ids, build(context, content))
        }

        private fun build(context: Context, content: WeekContent): RemoteViews {
            val open = PendingIntent.getActivity(
                context, 1, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            )
            return RemoteViews(context.packageName, R.layout.widget_week).apply {
                setTextViewText(R.id.week_amount, content.amount)
                setTextViewText(R.id.week_detail, content.detail)
                setImageViewBitmap(R.id.week_bars, bars(context, content))
                setOnClickPendingIntent(android.R.id.background, open)
                setInt(android.R.id.background, "setBackgroundResource", SpendWidget.background(context))
            }
        }

        /** Seven rounded bars over the day letters; today's in the limit colour, the rest quieter. */
        private fun bars(context: Context, content: WeekContent): Bitmap {
            val d = context.resources.displayMetrics.density
            val w = (150 * d).toInt()
            val h = (62 * d).toInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 10 * d
                textAlign = Paint.Align.CENTER
            }
            val labelRoom = 14 * d
            val barArea = h - labelRoom
            val slot = w / WeekContent.DAYS.toFloat()
            val barWidth = slot * 0.56f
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
                val barH = (content.bars[i] * barArea).coerceAtLeast(minBar)
                canvas.drawRoundRect(RectF(cx - barWidth / 2, barArea - barH, cx + barWidth / 2, barArea), barWidth / 2, barWidth / 2, paint)
                letters.color = if (isToday) Color.WHITE else Color.argb(150, 255, 255, 255)
                letters.isFakeBoldText = isToday
                canvas.drawText(DAY_LETTERS[i], cx, h - 2 * d, letters)
            }
            return bmp
        }
    }
}
