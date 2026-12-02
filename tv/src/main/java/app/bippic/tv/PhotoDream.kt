package app.bippic.tv

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.service.dreams.DreamService
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/**
 * The Fire TV / Android TV screensaver: the family's memories, trips and years, full screen,
 * with the transition, time per photo, captions, clock and map chosen in the TV's Settings.
 * Today's memories ("On this day") come first when there are any (the server puts them first),
 * then the usual mix; a gentle caption says where and when (owner, 2026-11-30).
 * Portraits are shown whole over a dim copy of themselves, never cropped to a strip.
 * Only what the family allows on the TV (the server decides); never the private vault.
 */
class PhotoDream : DreamService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** One full-screen layer: a dim, cropped fill behind, the whole photo on top. */
    private inner class Slot(root: FrameLayout) {
        val frame = FrameLayout(this@PhotoDream).apply { alpha = 0f }
        val fill = ImageView(this@PhotoDream).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0.3f }
        val photo = ImageView(this@PhotoDream)
        init {
            frame.addView(fill, FrameLayout.LayoutParams(-1, -1))
            frame.addView(photo, FrameLayout.LayoutParams(-1, -1))
            root.addView(frame, FrameLayout.LayoutParams(-1, -1))
        }
        fun show(bmp: Bitmap) {
            fill.setImageBitmap(bmp)
            photo.setImageBitmap(bmp)
            // Landscape photos fill the TV; portraits stay whole.
            photo.scaleType = if (bmp.width >= bmp.height) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
            fill.visibility = if (bmp.width >= bmp.height) View.GONE else View.VISIBLE
        }
    }

    private lateinit var a: Slot
    private lateinit var b: Slot
    private lateinit var clock: TextView
    private lateinit var caption: TextView
    private lateinit var captionBox: LinearLayout
    private lateinit var memoryLabel: TextView
    private lateinit var details: TextView
    private lateinit var corner: LinearLayout
    private lateinit var map: ImageView
    private lateinit var settings: TvSettings

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        a = Slot(root)
        b = Slot(root)
        settings = TvSettings(this)
        corner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setPadding(48, 28, 48, 28)
            background = GradientDrawable().apply { setColor(0x66000000); cornerRadius = 34f }
        }
        clock = TextView(this).apply {
            textSize = 54f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        // The caption: "On this day · 3 years ago" (memories only), the place, then the date and whose photo.
        captionBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        memoryLabel = TextView(this).apply {
            textSize = 13f; setTextColor(0xFFF2B35B.toInt()); letterSpacing = 0.12f; maxLines = 1; visibility = View.GONE
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        caption = TextView(this).apply { textSize = 20f; setTextColor(Color.WHITE); maxLines = 1 }
        details = TextView(this).apply { textSize = 15f; setTextColor(0xFFDDE5EC.toInt()); maxLines = 1; visibility = View.GONE }
        captionBox.addView(memoryLabel); captionBox.addView(caption); captionBox.addView(details)
        corner.addView(clock); corner.addView(captionBox)
        root.addView(corner, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, 64, 56) })
        // Where the photo was taken (Settings → Map), bottom left.
        map = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f; clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = 28f; setColor(0x66000000) }
        }
        root.addView(map, FrameLayout.LayoutParams(480, 270, Gravity.BOTTOM or Gravity.START).apply { setMargins(64, 0, 0, 56) })
        clock.visibility = if (settings.clock) View.VISIBLE else View.GONE
        captionBox.visibility = if (settings.captions) View.VISIBLE else View.GONE
        corner.visibility = if (settings.clock || settings.captions) View.VISIBLE else View.GONE
        setContentView(root)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        scope.launch { tickClock() }
        scope.launch { play() }
    }

    private suspend fun tickClock() {
        while (scope.isActive) {
            clock.text = DateFormat.getTimeFormat(this).format(Date())
            delay(10_000)
        }
    }

    private fun decode(api: TvApi, ph: Photo): Bitmap? = api.preview(ph.id)?.let { f ->
        runCatching { BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) }.getOrNull()
    }

    private suspend fun play() {
        HomePin.init(this) // the pinned certificate of a "Home Wi-Fi only" server, before any call
        val store = TvStore(this)
        val token = store.token
        if (token == null) { caption.text = "Open BipPic on this TV to link it"; return }
        // A photo frame's key opens only the frame (TvFrame.kt), not the family TV's screensaver.
        if (store.frame) { caption.text = "Open BipPic on this TV to see the family's photos"; return }
        val api = TvApi(this, store.server, token)
        var front = a
        var back = b
        var i = 0
        while (scope.isActive) {
            // The server picks (memories, trips, years, minus every exception); asked again each round.
            val photos = withContext(Dispatchers.IO) { runCatching { api.screensaver() }.getOrDefault(emptyList()) }
            if (photos.isEmpty()) { caption.text = "No family photos for the TV yet"; delay(60_000); continue }
            var next = scope.async(Dispatchers.IO) { decode(api, photos[0]) }
            for ((k, ph) in photos.withIndex()) {
                if (!scope.isActive) return
                val bmp = next.await()
                // The following photo loads while this one is on screen.
                next = scope.async(Dispatchers.IO) { photos.getOrNull(k + 1)?.let { decode(api, it) } }
                if (bmp == null) continue
                back.show(bmp)
                back.frame.scaleX = 1f; back.frame.scaleY = 1f; back.frame.translationX = 0f
                val n = i++
                val dir = if (n % 2 == 0) 1 else -1
                val width = (back.frame.parent as View).width.toFloat().coerceAtLeast(1f)
                // The transition chosen in Settings ("random" mixes them, one per photo).
                val style = if (settings.transition != "random") settings.transition
                    else listOf("kenburns", "fade", "slide", "zoom")[Math.floorMod(n * 7 + 3, 4)]
                when (style) {
                    "slide" -> {
                        back.frame.translationX = width
                        back.frame.alpha = 1f
                        back.frame.animate().translationX(0f).setDuration(1100).start()
                        front.frame.animate().translationX(-width).alpha(0f).setDuration(1100).start()
                    }
                    "zoom" -> {
                        back.frame.scaleX = 1.18f; back.frame.scaleY = 1.18f
                        back.frame.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(1400).start()
                        front.frame.animate().alpha(0f).setDuration(1200).start()
                    }
                    else -> {
                        back.frame.animate().alpha(1f).setDuration(1800).start()
                        front.frame.animate().alpha(0f).setDuration(1800).start()
                    }
                }
                // Ken Burns: a slow zoom and drift while the photo is on screen.
                if (style == "kenburns") AnimatorSet().apply {
                    playTogether(
                        ObjectAnimator.ofFloat(back.frame, View.SCALE_X, 1f, 1.07f),
                        ObjectAnimator.ofFloat(back.frame, View.SCALE_Y, 1f, 1.07f),
                        ObjectAnimator.ofFloat(back.frame, View.TRANSLATION_X, 0f, dir * 40f),
                    )
                    duration = settings.seconds * 1000L + 2000
                    interpolator = LinearInterpolator()
                    start()
                }
                showMap(api, ph)
                showCaption(ph)
                val t = front; front = back; back = t
                delay(settings.seconds * 1000L)
            }
            next.cancel()
        }
    }

    /** Where and when, fading from one photo to the next (Settings → Captions). */
    private fun showCaption(ph: Photo) {
        if (!settings.captions) return
        val date = if (ph.taken > 0) java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG).format(Date(ph.taken)) else null
        val place = listOfNotNull(ph.city, ph.country).joinToString(", ").ifBlank { null }
        val years = if (ph.memory && ph.taken > 0) {
            val now = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
            now - java.util.Calendar.getInstance().apply { timeInMillis = ph.taken }.get(java.util.Calendar.YEAR)
        } else 0
        captionBox.animate().alpha(0f).setDuration(400).withEndAction {
            memoryLabel.text = when {
                !ph.memory -> ""
                years <= 1 -> "ON THIS DAY  ·  A YEAR AGO"
                else -> "ON THIS DAY  ·  $years YEARS AGO"
            }
            memoryLabel.visibility = if (ph.memory) View.VISIBLE else View.GONE
            caption.text = place ?: date ?: ""
            val sub = listOfNotNull(if (place != null) date else null, ph.by?.let { "by $it" }).joinToString("  ·  ")
            details.text = sub
            details.visibility = if (sub.isBlank()) View.GONE else View.VISIBLE
            captionBox.animate().alpha(1f).setDuration(900).start()
        }.start()
    }

    /** The small map for this photo, or none (no place, or Map off). */
    private fun showMap(api: TvApi, ph: Photo) {
        if (!settings.map || !ph.geo) { map.animate().alpha(0f).setDuration(600).start(); return }
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                api.assetMap(ph.id, 640, 360)?.let { f -> runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() }
            }
            if (bmp == null) map.animate().alpha(0f).setDuration(600).start()
            else { map.setImageBitmap(bmp); map.animate().alpha(0.92f).setDuration(900).start() }
        }
    }

    override fun onDetachedFromWindow() {
        scope.cancel()
        super.onDetachedFromWindow()
    }
}
