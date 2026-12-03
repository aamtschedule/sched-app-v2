package com.aamt.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class ScheduleWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        renderAll(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_TOGGLE -> {
                val p = context.getSharedPreferences("prefs", Context.MODE_PRIVATE)
                p.edit().putInt("sem", if (p.getInt("sem", 2) == 2) 1 else 2).apply()
                renderAll(context)
            }
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            AppWidgetManager.ACTION_APPWIDGET_ENABLED,
            ACTION_REFRESH,
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                renderAll(context)                       // show cached data right away
                val pending = goAsync()
                Thread {
                    try { if (ScheduleRepo.fetchAll(context)) renderAll(context) }   // then refresh from the live data
                    catch (e: Exception) { }
                    finally { pending.finish() }
                }.start()
            }
        }
    }

    private fun renderAll(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, ScheduleWidget::class.java))
        if (ids.isEmpty()) return
        val sem = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getInt("sem", 2)
        val now = Calendar.getInstance()
        val today = try { ScheduleRepo.today(ctx, sem, now) } catch (e: Exception) { Today(emptyList(), null) }
        val exam = try { ScheduleRepo.nextExam(ctx, sem, now) } catch (e: Exception) { null }
        mgr.updateAppWidget(ids, build(ctx, today, sem, exam, now))
        scheduleNext(ctx, today, now)
    }

    private fun fmt12(m: Int): String {
        val h = m / 60
        val h12 = if (h % 12 == 0) 12 else h % 12
        return String.format(Locale.US, "%d:%02d %s", h12, m % 60, if (h >= 12) "PM" else "AM")
    }

    private fun words(t: Int): String {
        val h = t / 60
        val m = t % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            m > 0 -> "${m}m"
            else -> "<1m"
        }
    }

    private fun rid(ctx: Context, name: String) = ctx.resources.getIdentifier(name, "id", ctx.packageName)

    private fun build(ctx: Context, t: Today, sem: Int, exam: ExamInfo?, now: Calendar): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.widget_schedule)
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)

        v.setTextViewText(R.id.dayname, SimpleDateFormat("EEEE", Locale.getDefault()).format(now.time).uppercase())
        v.setTextViewText(R.id.date, SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(now.time))
        v.setTextViewText(R.id.sem, if (sem == 1) "1st Sem" else "2nd Sem")

        // exam countdown strip
        if (exam != null) {
            v.setViewVisibility(R.id.examBar, View.VISIBLE)
            v.setTextViewText(R.id.examPhase, exam.phase)
            v.setTextViewText(R.id.examName, exam.name)
            v.setTextViewText(R.id.examTime, exam.remaining)
        } else v.setViewVisibility(R.id.examBar, View.GONE)

        val current = t.classes.firstOrNull { nowMin >= it.start && nowMin < it.end }
        val upcoming = t.classes.filter { it.start > nowMin }.take(5)

        // NOW card
        if (t.closure == null && current != null) {
            v.setViewVisibility(R.id.nowCard, View.VISIBLE)
            v.setTextViewText(R.id.nowLabel, "NOW · ${words(current.end - nowMin).uppercase()} LEFT")
            v.setTextViewText(R.id.nowCode, current.id)
            v.setTextViewText(R.id.nowDesc, current.desc + (if (current.prof.isNotEmpty()) " · " + current.prof else ""))
            v.setTextViewText(R.id.nowTime, fmt12(current.start) + "\n– " + fmt12(current.end))
            for (id in intArrayOf(R.id.nowLabel, R.id.nowCode, R.id.nowDesc, R.id.nowTime)) v.setTextColor(id, current.color)
            val pct = ((nowMin - current.start) * 100 / (current.end - current.start).coerceAtLeast(1)).coerceIn(0, 100)
            v.setProgressBar(R.id.nowProgress, 100, pct, false)
            if (Build.VERSION.SDK_INT >= 31)
                v.setColorStateList(R.id.nowProgress, "setProgressTintList", ColorStateList.valueOf(current.color))
        } else v.setViewVisibility(R.id.nowCard, View.GONE)

        // notice (closure / nothing left)
        val notice = when {
            t.closure != null -> "No classes · " + t.closure
            current == null && upcoming.isEmpty() ->
                if (t.classes.isEmpty()) "No classes today" else "All classes done for today"
            else -> null
        }
        if (notice != null) {
            v.setViewVisibility(R.id.notice, View.VISIBLE)
            v.setTextViewText(R.id.notice, notice)
        } else v.setViewVisibility(R.id.notice, View.GONE)

        // upcoming class cards
        val shown = if (t.closure == null) upcoming else emptyList()
        for (i in 1..5) {
            val card = rid(ctx, "card$i")
            if (i <= shown.size) {
                val c = shown[i - 1]
                v.setViewVisibility(card, View.VISIBLE)
                v.setInt(rid(ctx, "bar$i"), "setBackgroundColor", c.color)
                v.setTextViewText(rid(ctx, "code$i"), c.id)
                v.setTextColor(rid(ctx, "code$i"), c.color)
                v.setTextViewText(rid(ctx, "desc$i"), c.desc)
                val meta = listOf(c.room, c.prof).filter { it.isNotEmpty() }.joinToString(" · ")
                v.setTextViewText(rid(ctx, "meta$i"), meta)
                v.setTextViewText(rid(ctx, "time$i"), fmt12(c.start) + "\n– " + fmt12(c.end))
            } else v.setViewVisibility(card, View.GONE)
        }

        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        v.setOnClickPendingIntent(R.id.root,
            PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), flags))
        v.setOnClickPendingIntent(R.id.sem,
            PendingIntent.getBroadcast(ctx, 1,
                Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_TOGGLE), flags))
        return v
    }

    /** Wake the widget at the next class start/end (or in 15 minutes) so "NOW" stays accurate. */
    private fun scheduleNext(ctx: Context, t: Today, now: Calendar) {
        try {
            val midnight = (now.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            var next = now.timeInMillis + 15 * 60 * 1000L
            for (c in t.classes) for (b in intArrayOf(c.start, c.end)) {
                val at = midnight + b * 60000L + 1000L
                if (at > now.timeInMillis && at < next) next = at
            }
            val pi = PendingIntent.getBroadcast(ctx, 2,
                Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_REFRESH),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
                .setAndAllowWhileIdle(AlarmManager.RTC, next, pi)
        } catch (e: Exception) { }
    }

    companion object {
        const val ACTION_TOGGLE = "com.aamt.schedule.TOGGLE_SEM"
        const val ACTION_REFRESH = "com.aamt.schedule.REFRESH"
    }
}
