package app.bippic.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.bippic.MainActivity
import app.bippic.app.DigestWords
import app.bippic.immich.Digest
import app.bippic.immich.Family
import app.bippic.immich.Immich
import app.bippic.immich.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Notifications without Google: the phone asks the family server every ~15 minutes (and when
 * the app opens) what is new: photos sent by family, join requests, a new version.
 */
object Notify {
    const val FROM_FAMILY = "from_family"
    const val FAMILY = "family"
    const val UPDATES = "updates"
    const val BACKUP = "backup_done"
    const val SENT = "sent"
    const val DIGEST = "weekly_digest"

    /** Where a tap leads (read by MainActivity). */
    const val EXTRA_OPEN = "open"

    fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        listOf(
            NotificationChannel(FROM_FAMILY, "Photos from family", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "When someone sends you photos or adds to a shared album" },
            NotificationChannel(FAMILY, "Family requests", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "When someone asks to join (admin)" },
            NotificationChannel(UPDATES, "App updates", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(BACKUP, "Backup", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "New photos backed up, or something needs you" },
            NotificationChannel(SENT, "Sent", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Confirmation when you send photos to family" },
            NotificationChannel(DIGEST, "Weekly family digest", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "On Sunday evening: this week in your family, made on your own server" },
        ).forEach(nm::createNotificationChannel)
    }

    fun show(context: Context, channel: String, id: Int, title: String, text: String, open: String? = null) {
        channels(context)
        val tap = PendingIntent.getActivity(context, id,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_OPEN, open),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setColor(0xFF8AB4FF.toInt())
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(tap).setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, n) }     // no permission: silently nothing
    }

    /** Checks the server for news; first run only records what exists (no flood of old news). */
    suspend fun check(context: Context) = withContext(Dispatchers.IO) {
        val immich = Immich.get(context)
        if (!immich.signedIn) return@withContext
        val prefs = context.getSharedPreferences("notify", Context.MODE_PRIVATE)
        val firstRun = !prefs.getBoolean("baseline", false)
        val me = immich.userId

        // 1. Shared albums: who added how many since last time (contributor counts).
        runCatching {
            val albums = JSONArray(immich.get("/api/albums?isShared=true"))
            for (i in 0 until albums.length()) {
                val a = albums.getJSONObject(i)
                val id = a.getString("id")
                val name = a.optString("albumName", "an album")
                val users = a.optJSONArray("albumUsers") ?: JSONArray()
                val names = (0 until users.length()).map { users.getJSONObject(it).optJSONObject("user") }
                    .filterNotNull().associate { it.optString("id") to it.optString("name").substringBefore(' ') }
                val counts = a.optJSONArray("contributorCounts") ?: JSONArray()
                for (k in 0 until counts.length()) {
                    val c = counts.getJSONObject(k)
                    val who = c.optString("userId")
                    if (who == me) continue
                    val n = c.optInt("assetCount")
                    val key = "c:$id:$who"
                    val before = prefs.getInt(key, -1)
                    if (!firstRun && before >= 0 && n > before) {
                        val added = n - before
                        val person = names[who] ?: "Someone"
                        val sentToMe = name.startsWith(person) || name.contains("& ")
                        show(context, FROM_FAMILY, (id + who).hashCode(),
                            if (sentToMe) "📷 $person sent you ${plural(added)}" else "📷 $person added ${plural(added)}",
                            if (sentToMe) "Open BipPic to see them (Sharing)." else "In “$name”", open = "sharing")
                    } else if (!firstRun && before < 0 && n > 0) {
                        show(context, FROM_FAMILY, (id + who).hashCode(), "📷 ${names[who] ?: "Someone"} shared ${plural(n)} with you",
                            "In “$name”", open = "sharing")
                    }
                    prefs.edit().putInt(key, n).apply()
                }
            }
        }

        // 2. Join requests (admin only).
        runCatching {
            val family = Family.get(context)
            if (family.isAdmin) {
                val seen = prefs.getStringSet("requests", emptySet())!!
                val now = family.requests()
                now.filter { it.id.toString() !in seen }.forEach { r ->
                    if (!firstRun) show(context, FAMILY, ("req" + r.id).hashCode(), "${r.name} wants to join the family",
                        (r.invitedBy?.let { "Invited by $it · " } ?: "") + "Tap to approve or refuse.", open = "family")
                }
                prefs.edit().putStringSet("requests", now.map { it.id.toString() }.toSet()).apply()
            }
        }

        // 3. A new version on the family server (once per version).
        runCatching {
            Updater.check(context)?.let { u ->
                if (prefs.getLong("update", 0) != u.versionCode) {
                    show(context, UPDATES, 4242, "A new BipPic is ready", "Tap to update (from your family server).", open = "update")
                    prefs.edit().putLong("update", u.versionCode).apply()
                }
            }
        }
        // 4. The weekly family digest: one gentle note on Sunday evening (this phone's time), if it's on
        //    (Settings > Weekly family digest; on for adults by default) and the week had new photos.
        runCatching {
            val cal = java.util.Calendar.getInstance()
            val isoDay = (cal.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7 + 1          // Sunday (1) -> 7, Monday (2) -> 1
            if (DigestWords.timeToAsk(Digest.noteOn(context), isoDay, cal.get(java.util.Calendar.HOUR_OF_DAY),
                    System.currentTimeMillis(), Digest.lastNoted(context))) {
                Digest.week(context)?.let { d ->
                    if (d.to > Digest.lastNoted(context)) {
                        DigestWords.notification(d)?.let { (title, text) -> show(context, DIGEST, 4343, title, text, open = "digest") }
                        Digest.setLastNoted(context, d.to)
                    }
                }
            }
        }
        prefs.edit().putBoolean("baseline", true).apply()
    }

    fun plural(n: Int) = if (n == 1) "1 photo" else "$n photos"

    fun schedule(context: Context) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("notify", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<NotifyWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }

}

class NotifyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result { Notify.check(applicationContext); return Result.success() }
}
