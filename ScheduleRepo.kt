package com.aamt.schedule

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

data class Cls(
    val key: String, val id: String, val desc: String, val color: Int,
    val room: String, val prof: String, val start: Int, val end: Int
)
data class Today(val classes: List<Cls>, val closure: String?)
data class ExamInfo(val phase: String, val name: String, val remaining: String)

object ScheduleRepo {
    private const val PROJECT = "schedule-3f07b"
    private const val KEY = "AIzaSyDk3u5hfhqe-X76lbWqDX-HIJVvrCHW0"
    private val COLS = listOf("sessions", "subjects", "sessionCancellations", "dayClosures", "examDates")
    private val LAB = Regex("lab|hangar|workshop|fabrication|simulation", RegexOption.IGNORE_CASE)
    private val DAYS = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

    private fun JSONObject.s(k: String): String = if (has(k)) optString(k, "") else ""
    private fun firstNonEmpty(vararg v: String?): String = v.firstOrNull { !it.isNullOrEmpty() } ?: ""
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    private fun arr(ctx: Context, col: String): JSONArray =
        try { JSONArray(prefs(ctx).getString("c_$col", "[]")) } catch (e: Exception) { JSONArray() }

    // ---------- Firestore REST ----------
    private fun fv(v: JSONObject): Any? = when {
        v.has("stringValue") -> v.getString("stringValue")
        v.has("integerValue") -> v.getString("integerValue").toLong()
        v.has("doubleValue") -> v.getDouble("doubleValue")
        v.has("booleanValue") -> v.getBoolean("booleanValue")
        v.has("timestampValue") -> v.getString("timestampValue")
        v.has("mapValue") -> {
            val o = JSONObject()
            val f = v.getJSONObject("mapValue").optJSONObject("fields")
            if (f != null) for (k in f.keys()) { val x = fv(f.getJSONObject(k)); if (x != null) o.put(k, x) }
            o
        }
        v.has("arrayValue") -> {
            val a = JSONArray()
            val items = v.getJSONObject("arrayValue").optJSONArray("values")
            if (items != null) for (i in 0 until items.length()) { val x = fv(items.getJSONObject(i)); if (x != null) a.put(x) }
            a
        }
        else -> null
    }

    /** Downloads the live schedule data. Returns true if at least one collection was refreshed. */
    fun fetchAll(ctx: Context): Boolean {
        var ok = false
        for (col in COLS) {
            try {
                val url = URL("https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents/$col?pageSize=300&key=$KEY")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("Referer", "https://aamtschedule.github.io/AAMT_1-3/index.html")
                if (conn.responseCode != 200) { conn.disconnect(); continue }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val docs = JSONObject(body).optJSONArray("documents")
                val out = JSONArray()
                if (docs != null) for (i in 0 until docs.length()) {
                    val d = docs.getJSONObject(i)
                    val o = JSONObject()
                    val f = d.optJSONObject("fields")
                    if (f != null) for (k in f.keys()) { val x = fv(f.getJSONObject(k)); if (x != null) o.put(k, x) }
                    o.put("id", d.getString("name").substringAfterLast('/'))
                    out.put(o)
                }
                prefs(ctx).edit().putString("c_$col", out.toString()).apply()
                ok = true
            } catch (e: Exception) { /* keep cached copy */ }
        }
        return ok
    }

    // ---------- today's classes (mirrors getEffectiveCourses on the site) ----------
    fun dateKey(c: Calendar) = String.format(Locale.US, "%04d-%02d-%02d",
        c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))

    private fun dayOf(dk: String): Int {
        val p = dk.split("-")
        val c = Calendar.getInstance()
        c.set(p[0].toInt(), p[1].toInt() - 1, p[2].toInt())
        return c.get(Calendar.DAY_OF_WEEK)
    }

    private fun closureApplies(x: JSONObject, dk: String): Boolean {
        val date = x.s("date")
        if (date.isEmpty()) return false
        val rep = x.s("repeat")
        val end = x.s("endDate")
        if (rep == "range" && end.isNotEmpty()) return dk >= date && dk <= end
        if (date == dk) return true
        if (rep == "weekly" && dk >= date) {
            val until = x.s("repeatUntil")
            if (until.isEmpty() || dk <= until) return try { dayOf(date) == dayOf(dk) } catch (e: Exception) { false }
        }
        return false
    }

    fun today(ctx: Context, sem: Int, now: Calendar): Today {
        val data = JSONObject(ctx.assets.open("schedule.json").bufferedReader().use { it.readText() })
        val base = data.getJSONObject(sem.toString()).getJSONArray("courses")
        val otherIds = HashSet<String>()
        val oc = data.getJSONObject(if (sem == 1) "2" else "1").getJSONArray("courses")
        for (i in 0 until oc.length()) otherIds.add(oc.getJSONObject(i).getString("id"))

        val dk = dateKey(now)
        val dayKey = DAYS[now.get(Calendar.DAY_OF_WEEK) - 1]
        val subjects = arr(ctx, "subjects")
        val sessions = arr(ctx, "sessions")

        // closure for today?
        val closures = arr(ctx, "dayClosures")
        for (i in 0 until closures.length()) {
            val x = closures.getJSONObject(i)
            if (closureApplies(x, dk)) return Today(emptyList(), firstNonEmpty(x.s("reason"), "No classes"))
        }

        fun meta(id: String): JSONObject? {
            for (i in 0 until subjects.length()) {
                val s = subjects.getJSONObject(i)
                if (firstNonEmpty(s.s("courseId"), s.s("id")) == id) return s
            }
            return null
        }
        fun baseCourse(id: String): JSONObject? {
            for (i in 0 until base.length()) { val c = base.getJSONObject(i); if (c.s("id") == id) return c }
            return null
        }
        fun make(key: String, id: String, room: String, sType: String, sH: Int, sM: Int, eH: Int, eM: Int): Cls? {
            val m = meta(id)
            if (m != null && m.optBoolean("noMoreClasses", false)) return null
            val b = baseCourse(id)
            val desc = firstNonEmpty(m?.s("desc"), b?.s("desc"), id)
            val color = try { Color.parseColor(firstNonEmpty(m?.s("color"), b?.s("color"), "#8099cc")) }
                        catch (e: Exception) { Color.parseColor("#8099cc") }
            val type = if (sType.isNotEmpty()) sType else if (LAB.containsMatchIn(room)) "lab" else "lecture"
            val mode = firstNonEmpty(m?.s("classMode"), "legacy")
            val instr = firstNonEmpty(m?.s("instructor"))
            val lec = firstNonEmpty(m?.s("instructorLecture"), m?.s("lectureInstructor"), instr)
            val lab = firstNonEmpty(m?.s("instructorLab"), m?.s("labInstructor"))
            val prof = if (mode == "standard" || type == "regular") instr else if (type == "lab") lab else lec
            return Cls(key, id, desc, color, room, prof, sH * 60 + sM, eH * 60 + eM)
        }

        val out = ArrayList<Cls>()

        // built-in timetable + overrides
        for (i in 0 until base.length()) {
            val c = base.getJSONObject(i)
            val slot = c.s("slotId")
            val o = if (slot.isEmpty()) null else
                (0 until sessions.length()).map { sessions.getJSONObject(it) }.firstOrNull { it.s("slotId") == slot }
            try {
                if (o == null) {
                    val days = c.getJSONArray("days")
                    var hit = false
                    for (d in 0 until days.length()) if (days.getString(d) == dayKey) hit = true
                    if (!hit) continue
                    make(slot, c.getString("id"), c.s("room"), "", c.getInt("startH"), c.getInt("startM"),
                        c.getInt("endH"), c.getInt("endM"))?.let { out.add(it) }
                } else {
                    if (o.optBoolean("hidden", false)) continue
                    val day = firstNonEmpty(o.s("day"), c.getJSONArray("days").getString(0))
                    if (day != dayKey) continue
                    val room = firstNonEmpty(o.s("room"), c.s("room"))
                    fun n(k: String, def: Int) = if (o.has(k)) o.getInt(k) else def
                    make(slot, c.getString("id"), room, o.s("sessionType"),
                        n("startH", c.getInt("startH")), n("startM", c.getInt("startM")),
                        n("endH", c.getInt("endH")), n("endM", c.getInt("endM")))?.let { out.add(it) }
                }
            } catch (e: Exception) { /* TBA or malformed */ }
        }

        // extra sessions added from the admin page
        for (j in 0 until sessions.length()) {
            val o = sessions.getJSONObject(j)
            if (o.s("slotId").isNotEmpty()) continue
            val cid = o.s("courseId")
            if (cid.isEmpty() || otherIds.contains(cid)) continue
            if (o.s("day") != dayKey) continue
            try {
                make(o.s("id"), cid, firstNonEmpty(o.s("room"), "TBA"), o.s("sessionType"),
                    o.getInt("startH"), o.getInt("startM"), o.getInt("endH"), o.getInt("endM"))?.let { out.add(it) }
            } catch (e: Exception) { }
        }

        // cancellations for today
        val cancels = arr(ctx, "sessionCancellations")
        val cancelled = HashSet<String>()
        for (i in 0 until cancels.length()) {
            val x = cancels.getJSONObject(i)
            if (x.s("date") == dk) cancelled.add(x.s("sessionKey"))
        }
        return Today(out.filter { it.key !in cancelled }.sortedBy { it.start }, null)
    }

    // ---------- exam countdown (Prelim etc.) ----------
    fun nextExam(ctx: Context, sem: Int, now: Calendar): ExamInfo? {
        val ex = arr(ctx, "examDates")
        val list = ArrayList<Pair<Long, JSONObject>>()
        for (i in 0 until ex.length()) {
            val e = ex.getJSONObject(i)
            val date = e.s("date")
            if (date.isEmpty()) continue
            val semV = e.s("semester")
            if (semV.isNotEmpty() && semV.toIntOrNull() != sem) continue
            try {
                val dp = date.split("-")
                val tp = firstNonEmpty(e.s("time"), "08:00").split(":")
                val c = Calendar.getInstance()
                c.set(dp[0].toInt(), dp[1].toInt() - 1, dp[2].toInt(), tp[0].toInt(), tp.getOrElse(1) { "0" }.toInt(), 0)
                c.set(Calendar.MILLISECOND, 0)
                if (c.timeInMillis > now.timeInMillis) list.add(Pair(c.timeInMillis, e))
            } catch (e2: Exception) { }
        }
        if (list.isEmpty()) return null
        list.sortBy { it.first }
        val first = list[0]
        val phase = firstNonEmpty(first.second.s("examType"), "Exam")
        val same = list.count { firstNonEmpty(it.second.s("examType"), "Exam") == phase }
        val name = firstNonEmpty(first.second.s("name"), "$phase Examination") + (if (same > 1) " +${same - 1}" else "")
        val mins = ((first.first - now.timeInMillis) / 60000).toInt()
        val d = mins / 1440
        val h = (mins % 1440) / 60
        val m = mins % 60
        val rem = if (d > 0) String.format(Locale.US, "%dd %02dh %02dm", d, h, m)
                  else String.format(Locale.US, "%02dh %02dm", h, m)
        return ExamInfo(phase.uppercase(Locale.US), name, rem)
    }
}
