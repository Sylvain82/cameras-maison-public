package fr.maison.cameras

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONObject
import java.util.Calendar
import kotlin.concurrent.thread

/** Programmation d'un climatiseur : heure d'allumage et/ou d'extinction, chaque jour. */
data class AcSchedule(
    val onEnabled: Boolean = false,
    val onMinutes: Int = 7 * 60,   // 07:00
    val offEnabled: Boolean = false,
    val offMinutes: Int = 22 * 60, // 22:00
)

/**
 * Programmations horaires des climatiseurs, exécutées par le téléphone (réveil Android).
 * Chaque déclenchement coûte une requête Daikin (sur 200 par jour).
 */
object ClimateSchedule {
    private fun prefs(c: Context) = c.getSharedPreferences("climate_schedule", Context.MODE_PRIVATE)
    private fun key(deviceId: String, pointId: String) = "$deviceId|$pointId"

    fun get(c: Context, u: AcUnit): AcSchedule {
        val j = prefs(c).getString(key(u.deviceId, u.pointId), null)?.let { JSONObject(it) } ?: return AcSchedule()
        return AcSchedule(j.optBoolean("onE"), j.optInt("on", 420), j.optBoolean("offE"), j.optInt("off", 1320))
    }

    fun set(c: Context, u: AcUnit, s: AcSchedule) {
        val j = JSONObject().put("onE", s.onEnabled).put("on", s.onMinutes)
            .put("offE", s.offEnabled).put("off", s.offMinutes).put("name", u.name)
        prefs(c).edit().putString(key(u.deviceId, u.pointId), j.toString()).apply()
        rescheduleAll(c)
    }

    /** (Re)programme tous les réveils : appelé après un changement, au démarrage du téléphone et après chaque déclenchement. */
    fun rescheduleAll(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        prefs(c).all.forEach { (k, v) ->
            val (deviceId, pointId) = k.split("|").let { it[0] to it.getOrElse(1) { "" } }
            val j = runCatching { JSONObject(v as String) }.getOrNull() ?: return@forEach
            for (on in listOf(true, false)) {
                val enabled = j.optBoolean(if (on) "onE" else "offE")
                val minutes = j.optInt(if (on) "on" else "off")
                val pi = pending(c, deviceId, pointId, on)
                am.cancel(pi)
                if (!enabled) continue
                val at = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, minutes / 60); set(Calendar.MINUTE, minutes % 60)
                    set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    if (timeInMillis <= System.currentTimeMillis() + 5_000) add(Calendar.DAY_OF_MONTH, 1)
                }.timeInMillis
                val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
                if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    private fun pending(c: Context, deviceId: String, pointId: String, on: Boolean): PendingIntent {
        val i = Intent(c, ClimateAlarmReceiver::class.java)
            .setAction("fr.maison.cameras.CLIM_${if (on) "ON" else "OFF"}")
            .putExtra("device", deviceId).putExtra("point", pointId).putExtra("on", on)
            .setData(android.net.Uri.parse("clim://$deviceId/$pointId/${if (on) "on" else "off"}"))
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

/** Exécute une programmation (allumer / éteindre) puis replanifie le lendemain. */
class ClimateAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        thread {
            try {
                if (intent.action == Intent.ACTION_BOOT_COMPLETED) return@thread
                val device = intent.getStringExtra("device") ?: return@thread
                val point = intent.getStringExtra("point") ?: return@thread
                val on = intent.getBooleanExtra("on", false)
                val unit = AcUnit(device, point, "", !on, "auto", emptyList(), null, 16.0, 30.0, 0.5, null, null)
                runCatching { DaikinClient(context).setPower(unit, on) }
            } finally {
                ClimateSchedule.rescheduleAll(context)
                pending.finish()
            }
        }
    }
}
