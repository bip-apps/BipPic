package app.bippic.storage

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.bippic.immich.Immich
import app.bippic.library.Images
import app.bippic.library.Library
import app.bippic.library.LibraryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Smart storage (owner idea): the phone stays light by itself, and old memories are still there
 * when wanted.
 *
 * Free up space (owner, 2026-11-30: never by itself): the person reviews what is safely on the server
 * ([reviewCandidates]) and approves what to remove, once; those local copies are confirmed by the server
 * again right before deletion ([verifiedOnServer]) and go to Android's trash (recoverable 30 days).
 * The old automatic "Smart delete" is gone: an approval never carries over to later.
 *
 * Smart download: at home (Wi-Fi + charging), predict what this person will want soon and keep
 * a sharp preview of it on the phone, within a budget.
 */
object SmartStorage {
    data class Settings(val deleteOn: Boolean, val olderThanMonths: Int, val keepUnderGb: Int,
                        val downloadOn: Boolean, val offlineBudgetGb: Int)

    fun settings(context: Context): Settings {
        val p = context.getSharedPreferences("smart", Context.MODE_PRIVATE)
        // Automatic deleting was removed: switch it off for anyone who had turned it on.
        if (p.getBoolean("delete_on", false)) p.edit().putBoolean("delete_on", false).apply()
        return Settings(false, p.getInt("months", 6), p.getInt("keep_gb", 12),
            p.getBoolean("download_on", true), p.getInt("offline_gb", 2))
    }

    fun save(context: Context, s: Settings) {
        context.getSharedPreferences("smart", Context.MODE_PRIVATE).edit()
            .putBoolean("delete_on", s.deleteOn).putInt("months", s.olderThanMonths).putInt("keep_gb", s.keepUnderGb)
            .putBoolean("download_on", s.downloadOn).putInt("offline_gb", s.offlineBudgetGb).apply()
        SmartDownloadWorker.schedule(context)
    }

    /** True when Android lets BipPic move items to the trash without asking each time (Android 12+). */
    fun canManageMedia(context: Context): Boolean = Build.VERSION.SDK_INT >= 31 && MediaStore.canManageMedia(context)

    /** What the person may choose to remove: local items already linked to a server copy, oldest first. */
    fun reviewCandidates(context: Context, keepFavourites: Boolean, keepRecentDays: Int): List<LibraryDb.Local> {
        val db = LibraryDb.get(context)
        val links = db.links()
        val recent = System.currentTimeMillis() - keepRecentDays * 86_400_000L
        return db.local(order = "taken ASC").filter {
            it.uri in links && !(keepFavourites && it.favourite) && (keepRecentDays <= 0 || it.taken < recent)
        }
    }

    /** What Smart delete would remove now, oldest first, and how many bytes that frees. */
    fun deleteCandidates(context: Context): Pair<List<LibraryDb.Local>, Long> {
        val s = settings(context)
        val db = LibraryDb.get(context)
        val links = db.links()
        val now = System.currentTimeMillis()
        val keepRecent = now - 30L * 86_400_000
        val cutoff = Calendar.getInstance().apply { add(Calendar.MONTH, -s.olderThanMonths) }.timeInMillis
        val local = db.local(order = "taken ASC")
        val safe = local.filter { it.uri in links && !it.favourite && it.taken < keepRecent }
        val total = local.sumOf { it.size }
        val budget = s.keepUnderGb.toLong() * 1024 * 1024 * 1024
        var over = total - budget
        val picked = safe.filter { l ->
            when {
                l.taken < cutoff -> { over -= l.size; true }
                over > 0 -> { over -= l.size; true }
                else -> false
            }
        }
        return picked to picked.sumOf { it.size }
    }

    /**
     * The last safety gate before anything leaves the phone: for each candidate, re-read the file,
     * recompute its SHA-1 (no cached value), and ask Immich now whether it holds exactly that
     * file, as the asset we linked, and not in its trash. Only those come back. If the server
     * can't be reached or says anything else, the item is kept.
     */
    fun verifiedOnServer(context: Context, items: List<LibraryDb.Local>): List<LibraryDb.Local> {
        val immich = Immich.get(context)
        if (items.isEmpty() || immich.route(force = true) == null) return emptyList()
        val links = LibraryDb.get(context).links()
        val ok = mutableListOf<LibraryDb.Local>()
        for (chunk in items.chunked(100)) {
            val withSha = chunk.mapNotNull { l -> Library.sha1(context, l, fresh = true)?.let { l to it } }
            if (withSha.isEmpty()) continue
            val check = org.json.JSONArray()
            withSha.forEachIndexed { i, (_, sha) -> check.put(org.json.JSONObject().put("id", i.toString()).put("checksum", sha)) }
            val results = runCatching {
                org.json.JSONObject(immich.post("/api/assets/bulk-upload-check", org.json.JSONObject().put("assets", check)))
                    .getJSONArray("results")
            }.getOrNull() ?: return ok          // server gone mid-way: keep everything not yet confirmed
            for (r in 0 until results.length()) {
                val res = results.getJSONObject(r)
                val (local, _) = withSha[res.getString("id").toInt()]
                val confirmed = res.optString("action") == "reject" &&
                    res.optString("reason") == "duplicate" &&
                    res.optString("assetId") == links[local.uri] &&
                    !res.optBoolean("isTrashed", false)
                if (confirmed) ok += local
            }
        }
        return ok
    }

    /** A request that moves [items] to Android's trash (no prompt if media management is allowed). */
    fun trashRequest(context: Context, items: List<LibraryDb.Local>): PendingIntent? {
        if (Build.VERSION.SDK_INT < 30 || items.isEmpty()) return null
        return MediaStore.createTrashRequest(context.contentResolver, items.map { Uri.parse(it.uri) }, true)
    }

    fun afterTrashed(context: Context, items: List<LibraryDb.Local>) {
        LibraryDb.get(context).forgetLocal(items.map { it.uri })
    }

    /**
     * What this person will likely want to look at soon, best first, with the reason shown in
     * the app: on this day (next 7 days, past years), recently viewed moments, favourites.
     */
    fun predictions(context: Context): List<Pair<String, String>> {
        val db = LibraryDb.get(context)
        val remote = db.remote()
        val out = LinkedHashMap<String, String>()
        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.DAY_OF_YEAR)
        val thisYear = cal.get(Calendar.YEAR)
        val c = Calendar.getInstance()
        remote.forEach { r ->
            c.timeInMillis = r.taken
            val d = c.get(Calendar.DAY_OF_YEAR) - today
            if (c.get(Calendar.YEAR) < thisYear && d in 0..7) out.putIfAbsent(r.id, "On this day, next 7 days")
        }
        // Moments around what was opened recently (same day, other photos).
        val viewed = db.recentlyViewed(System.currentTimeMillis() - 14L * 86_400_000).toHashSet()
        val viewedDays = remote.filter { it.id in viewed }.map { it.taken / 86_400_000 }.toHashSet()
        remote.forEach { r -> if (r.taken / 86_400_000 in viewedDays) out.putIfAbsent(r.id, "Moments you opened recently") }
        remote.filter { it.favourite }.forEach { out.putIfAbsent(it.id, "Favourites") }
        return out.toList()
    }
}

/** Runs Smart download at home: unmetered network, charging, server reachable. */
class SmartDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val s = SmartStorage.settings(ctx)
        val immich = Immich.get(ctx)
        if (!s.downloadOn || !immich.signedIn) return@withContext Result.success()
        if (immich.route(force = true) == null) return@withContext Result.retry()
        runCatching { Library.syncServer(ctx) }
        val db = LibraryDb.get(ctx)
        val budget = s.offlineBudgetGb.toLong() * 1024 * 1024 * 1024
        val wanted = SmartStorage.predictions(ctx)
        val wantedIds = wanted.map { it.first }.toHashSet()
        // Make room: drop kept items that are no longer predicted.
        db.offline().forEach { (id, path) -> if (id !in wantedIds) { File(path).delete(); db.removeOffline(id) } }
        var used = db.offlineBytes()
        val have = db.offline()
        val onPhone = db.links().values.toHashSet()
        for ((id, reason) in wanted) {
            if (isStopped || used >= budget) break
            if (id in have || id in onPhone) continue      // already here
            val (file, bytes) = Images.keepOffline(ctx, id) ?: continue
            db.addOffline(id, file.path, bytes, reason)
            used += bytes
        }
        Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val c = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("smart-download", ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<SmartDownloadWorker>(6, TimeUnit.HOURS).setConstraints(c).build())
        }
    }
}
