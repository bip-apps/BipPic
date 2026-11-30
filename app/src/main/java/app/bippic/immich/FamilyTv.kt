package app.bippic.immich

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * The family TV, from the phone: share my library with it (on by default, read-only), hide
 * exceptions (photos, albums, people), see what is hidden, and "Show on TV".
 * The server enforces the exceptions; a hidden photo never reaches a TV.
 */
object FamilyTv {
    data class Tv(val id: Int, val name: String, val online: Boolean)
    data class Rule(val id: Long, val kind: String, val label: String, val count: Int)

    // Enforces a pinned certificate for a "Home Wi-Fi only" server ([HomePin]).
    private val client = HomePin.secure(OkHttpClient.Builder()).connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val JSON = "application/json".toMediaType()

    fun showMine(context: Context): Boolean =
        context.getSharedPreferences("family_tv", Context.MODE_PRIVATE).getBoolean("show_mine", true)

    /** Turns sharing with the family TV on or off (Immich partner sharing, read-only). */
    fun setShowMine(context: Context, on: Boolean) {
        context.getSharedPreferences("family_tv", Context.MODE_PRIVATE).edit().putBoolean("show_mine", on).apply()
        apply(context)
    }

    /** Makes Immich match the setting (called at start, cheap when nothing changes). */
    fun apply(context: Context) {
        val immich = Immich.get(context)
        val tvUser = JSONObject(family(context, "GET", "/family/tv-account")).getString("user_id")
        val partners = JSONArray(immich.get("/api/partners?direction=shared-by"))
        val sharing = (0 until partners.length()).any { partners.getJSONObject(it).optString("id") == tvUser }
        when {
            showMine(context) && !sharing -> immich.post("/api/partners", JSONObject().put("sharedWithId", tvUser))
            !showMine(context) && sharing -> immich.delete("/api/partners/$tvUser", JSONObject())
        }
    }

    fun tvs(context: Context): List<Tv> {
        val a = JSONArray(family(context, "GET", "/family/tvs"))
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Tv(it.getInt("id"), it.getString("name"), it.optBoolean("online")) }
    }

    /** Admin: rename a TV ("Living room"). */
    fun rename(context: Context, tvId: Int, name: String) { family(context, "PUT", "/family/tvs/$tvId", JSONObject().put("name", name)) }

    /** Admin: unlink a TV; it stops showing anything at once. */
    fun unlink(context: Context, tvId: Int) { family(context, "DELETE", "/family/tvs/$tvId") }

    fun cast(context: Context, tvId: Int, assetIds: List<String>, slideshow: Boolean) {
        family(context, "POST", "/family/tv-cast", JSONObject().put("tv_id", tvId).put("asset_ids", JSONArray(assetIds))
            .put("mode", if (slideshow) "slideshow" else "photo"))
    }

    fun hide(context: Context, assetIds: List<String>, kind: String = "asset", value: String = "", label: String = "") {
        family(context, "POST", "/family/tv-hide", JSONObject().put("asset_ids", JSONArray(assetIds))
            .put("kind", kind).put("value", value).put("label", label))
    }

    fun unhide(context: Context, assetIds: List<String>) {
        family(context, "POST", "/family/tv-unhide", JSONObject().put("asset_ids", JSONArray(assetIds)))
    }

    /** (my rules, automatic counts by reason). */
    fun hidden(context: Context): Pair<List<Rule>, Map<String, Int>> {
        val o = JSONObject(family(context, "GET", "/family/tv-hidden"))
        val r = o.getJSONArray("rules")
        val rules = (0 until r.length()).map { r.getJSONObject(it) }
            .map { Rule(it.getLong("id"), it.getString("kind"), it.getString("label"), it.optInt("count")) }
        val auto = o.optJSONObject("automatic") ?: JSONObject()
        return rules to auto.keys().asSequence().associateWith { auto.getInt(it) }
    }

    fun dropRule(context: Context, id: Long) { family(context, "DELETE", "/family/tv-rule/$id") }

    /** Album and person rules follow new photos: re-send their current photos (from the backup job). */
    fun refreshRules(context: Context) {
        val immich = Immich.get(context)
        val a = JSONArray(family(context, "GET", "/family/tv-rules/refresh"))
        for (i in 0 until a.length()) {
            val rule = a.getJSONObject(i)
            val filter = JSONObject().put("size", 1000)
            if (rule.getString("kind") == "album") filter.put("albumIds", JSONArray().put(rule.getString("value")))
            else filter.put("personIds", JSONArray().put(rule.getString("value")))
            val items = JSONObject(immich.post("/api/search/metadata", filter)).getJSONObject("assets").getJSONArray("items")
            hide(context, (0 until items.length()).map { items.getJSONObject(it).getString("id") }, rule.getString("kind"), rule.getString("value"))
        }
    }

    /** All photos of an album or a person (to hide them from the TV, now and later). */
    fun idsOf(context: Context, kind: String, value: String): List<String> {
        val filter = JSONObject().put("size", 1000)
        if (kind == "album") filter.put("albumIds", JSONArray().put(value)) else filter.put("personIds", JSONArray().put(value))
        val items = JSONObject(Immich.get(context).post("/api/search/metadata", filter)).getJSONObject("assets").getJSONArray("items")
        return (0 until items.length()).map { items.getJSONObject(it).getString("id") }
    }

    private fun family(context: Context, method: String, path: String, body: JSONObject? = null): String {
        val base = Family.get(context).serverUrl
        val key = Immich.get(context).authHeader().second
        val b = Request.Builder().url(base + path).header("x-api-key", key)
        when (method) {
            "GET" -> b.get()
            "DELETE" -> b.delete()
            "PUT" -> b.put((body ?: JSONObject()).toString().toRequestBody(JSON))
            else -> b.post((body ?: JSONObject()).toString().toRequestBody(JSON))
        }
        return client.newCall(b.build()).execute().use {
            val text = it.body.string()
            if (!it.isSuccessful) throw ImmichException(it.code, runCatching { JSONObject(text).optString("detail") }.getOrNull()?.ifBlank { null } ?: "HTTP ${it.code}")
            text
        }
    }
}
