package com.alienfarm

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// ============================================================================
//  ALIEN FARM PALS - single-file Android game (no libraries, no assets).
//  Plant alien crops, wait, harvest, level up, unlock new crops.
// ============================================================================

class MainActivity : Activity() {
    private lateinit var game: GameView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        game = GameView(this)
        setContentView(game)
    }

    override fun onPause() {
        super.onPause()
        game.save()
    }
}

/** Change these numbers to rebalance the game. growSec = seconds to grow. */
data class Crop(
    val name: String,
    val cost: Int,
    val sell: Int,
    val xp: Int,
    val growSec: Int,
    val level: Int,
    val color: Int,
)

val CROPS = listOf(
    Crop("Paple", 5, 12, 5, 6, 1, Color.parseColor("#4FC3FF")),
    Crop("Namog", 10, 26, 8, 10, 2, Color.parseColor("#FF9A2E")),
    Crop("Tarroc", 20, 55, 12, 15, 3, Color.parseColor("#FF5FD2")),
    Crop("Motato", 35, 95, 18, 22, 4, Color.parseColor("#E64040")),
    Crop("Nolem", 60, 170, 25, 30, 5, Color.parseColor("#4CD68A")),
)

private class FloatText(val text: String, var x: Float, var y: Float, val color: Int, var age: Float = 0f)
private class Spark(var x: Float, var y: Float, var vx: Float, var vy: Float, val color: Int, var life: Float)

class GameView(context: Context) : View(context) {

    // ---- game state -------------------------------------------------------
    private var coins = 30
    private var xp = 0
    private var level = 1
    private var selected = 0
    private val plotCrop = IntArray(9) { -1 }          // -1 = empty, else index into CROPS
    private val plotPlantedAt = LongArray(9)           // wall-clock millis, so crops grow while app is closed

    private val prefs = context.getSharedPreferences("alien_farm_pals", Context.MODE_PRIVATE)
    private val floats = ArrayList<FloatText>()
    private val sparks = ArrayList<Spark>()
    private var toast = ""
    private var toastLeft = 0f
    private var lastNanos = System.nanoTime()
    private var time = 0f
    private val tone: ToneGenerator? = try { ToneGenerator(AudioManager.STREAM_MUSIC, 55) } catch (e: Exception) { null }

    // ---- layout (filled in onSizeChanged) ---------------------------------
    private var w = 0f
    private var h = 0f
    private var gridCx = 0f
    private var gridCy = 0f
    private var tileW = 0f
    private var tileH = 0f
    private var unit = 0f
    private val harvestAllRect = RectF()
    private val cropRects = Array(CROPS.size) { RectF() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val path = Path()

    init {
        load()
        isClickable = true
    }

    // ======================================================================
    //  Rules
    // ======================================================================
    private fun xpNeed(l: Int) = 20 + 15 * (l - 1)
    private fun unlocked(i: Int) = level >= CROPS[i].level
    private fun progress(p: Int): Float {
        if (plotCrop[p] < 0) return 0f
        val total = CROPS[plotCrop[p]].growSec * 1000f
        return ((System.currentTimeMillis() - plotPlantedAt[p]) / total).coerceIn(0f, 1f)
    }
    private fun secsLeft(p: Int): Int {
        val total = CROPS[plotCrop[p]].growSec * 1000L
        return max(0L, (total - (System.currentTimeMillis() - plotPlantedAt[p]) + 999) / 1000).toInt()
    }
    private fun isReady(p: Int) = plotCrop[p] >= 0 && progress(p) >= 1f
    private fun readyCount() = (0 until 9).count { isReady(it) }

    private fun say(msg: String, secs: Float = 1.8f) { toast = msg; toastLeft = secs }
    private fun beep(kind: Int, ms: Int) { try { tone?.startTone(kind, ms) } catch (e: Exception) { } }

    private fun tapPlot(p: Int) {
        val (px, py) = plotCenter(p)
        when {
            plotCrop[p] < 0 -> {
                val c = CROPS[selected]
                if (!unlocked(selected)) { say("${c.name} unlocks at level ${c.level}"); beep(ToneGenerator.TONE_PROP_NACK, 120); return }
                if (coins < c.cost) { say("Need ${c.cost} coins for a ${c.name} seed"); beep(ToneGenerator.TONE_PROP_NACK, 120); return }
                coins -= c.cost
                plotCrop[p] = selected
                plotPlantedAt[p] = System.currentTimeMillis()
                say("Planted ${c.name} (-${c.cost} coins)")
                beep(ToneGenerator.TONE_PROP_BEEP, 70)
                save()
            }
            isReady(p) -> harvest(p, px, py)
            else -> { say("${CROPS[plotCrop[p]].name} is growing... ${secsLeft(p)}s left"); beep(ToneGenerator.TONE_PROP_BEEP, 30) }
        }
    }

    private fun harvest(p: Int, px: Float, py: Float) {
        val c = CROPS[plotCrop[p]]
        plotCrop[p] = -1
        coins += c.sell
        xp += c.xp
        floats.add(FloatText("+${c.sell} coins", px, py - unit * 2.2f, Color.parseColor("#FFE066")))
        floats.add(FloatText("+${c.xp} XP", px, py - unit * 3.1f, Color.parseColor("#9BFFD0")))
        for (i in 0 until 16) {
            val a = (Math.random() * PI * 2).toFloat()
            val s = unit * (2f + Math.random().toFloat() * 4f)
            sparks.add(Spark(px, py - unit, cos(a) * s, sin(a) * s - unit * 4f, c.color, 0.8f))
        }
        beep(ToneGenerator.TONE_PROP_ACK, 120)
        while (xp >= xpNeed(level)) {
            xp -= xpNeed(level)
            level++
            val unlockedNow = CROPS.firstOrNull { it.level == level }
            say("LEVEL UP! Level $level" + (if (unlockedNow != null) "  Unlocked: ${unlockedNow.name}!" else ""), 3f)
            beep(ToneGenerator.TONE_CDMA_CONFIRM, 250)
        }
        // safety net: never leave the player with no coins and nothing growing
        if (coins < CROPS.minOf { it.cost } && (0 until 9).all { plotCrop[it] < 0 }) {
            coins += 10
            say("The aliens left you 10 coins!")
        }
        save()
    }

    private fun harvestAll() {
        var n = 0
        for (p in 0 until 9) if (isReady(p)) { val (x, y) = plotCenter(p); harvest(p, x, y); n++ }
        if (n == 0) say("Nothing is ready yet")
    }

    // ======================================================================
    //  Saving
    // ======================================================================
    fun save() {
        val sb = StringBuilder("$coins,$xp,$level,$selected;")
        for (p in 0 until 9) sb.append(plotCrop[p]).append(':').append(plotPlantedAt[p]).append(',')
        prefs.edit().putString("save", sb.toString()).apply()
    }

    private fun load() {
        try {
            val s = prefs.getString("save", null) ?: return
            val parts = s.split(";")
            val a = parts[0].split(",").map { it.toInt() }
            coins = a[0]; xp = a[1]; level = max(1, a[2]); selected = a[3].coerceIn(0, CROPS.size - 1)
            if (!unlocked(selected)) selected = 0
            val plots = parts[1].split(",").filter { it.isNotBlank() }
            for ((i, e) in plots.withIndex()) {
                if (i >= 9) break
                val kv = e.split(":")
                val c = kv[0].toInt()
                if (c in CROPS.indices) { plotCrop[i] = c; plotPlantedAt[i] = kv[1].toLong() }
            }
        } catch (e: Exception) {
            // corrupted save: start fresh
            coins = 30; xp = 0; level = 1; selected = 0
            plotCrop.fill(-1)
        }
    }

    // ======================================================================
    //  Layout + input
    // ======================================================================
    override fun onSizeChanged(nw: Int, nh: Int, ow: Int, oh: Int) {
        w = nw.toFloat(); h = nh.toFloat()
        tileW = min(w * 0.31f, h * 0.17f)
        tileH = tileW * 0.56f
        unit = tileW * 0.3f
        gridCx = w / 2f
        gridCy = h * 0.46f
        harvestAllRect.set(w * 0.58f, h * 0.025f, w * 0.97f, h * 0.025f + h * 0.055f)
        val barTop = h * 0.835f
        val gap = w * 0.015f
        val bw = (w - gap * 6) / 5f
        for (i in CROPS.indices) cropRects[i].set(gap + i * (bw + gap), barTop, gap + i * (bw + gap) + bw, h - h * 0.025f)
    }

    /** Screen position of the middle of plot p (0..8, row-major). */
    private fun plotCenter(p: Int): Pair<Float, Float> {
        val r = p / 3; val c = p % 3
        val x = gridCx + (c - r) * tileW / 2f
        val y = gridCy + (c + r - 2) * tileH / 2f
        return Pair(x, y)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_DOWN) return true
        val x = e.x; val y = e.y
        if (harvestAllRect.contains(x, y)) { harvestAll(); return true }
        for (i in CROPS.indices) if (cropRects[i].contains(x, y)) {
            if (unlocked(i)) { selected = i; beep(ToneGenerator.TONE_PROP_BEEP, 30); save() }
            else { say("${CROPS[i].name} unlocks at level ${CROPS[i].level}"); beep(ToneGenerator.TONE_PROP_NACK, 120) }
            return true
        }
        // grid hit-test: undo the isometric projection (shifted up a bit so tall crops are easy to tap)
        val dx = (x - gridCx) / (tileW / 2f)
        val dy = (y + tileH * 0.35f - gridCy) / (tileH / 2f)
        val c = Math.round(1f + (dx + dy) / 2f)
        val r = Math.round(1f + (dy - dx) / 2f)
        if (c in 0..2 && r in 0..2) tapPlot(r * 3 + c)
        return true
    }

    // ======================================================================
    //  Drawing
    // ======================================================================
    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = min(0.05f, (now - lastNanos) / 1e9f)
        lastNanos = now
        time += dt
        if (toastLeft > 0) toastLeft -= dt

        drawBackground(canvas)
        for (r in 0 until 3) for (c in 0 until 3) {
            val p = r * 3 + c
            val (x, y) = plotCenter(p)
            drawTile(canvas, x, y, isReady(p))
            if (plotCrop[p] >= 0) drawPlant(canvas, p, x, y)
        }
        updateEffects(canvas, dt)
        drawHud(canvas)
        drawCropBar(canvas)
        postInvalidateOnAnimation()
    }

    private fun drawBackground(cv: Canvas) {
        fill.shader = android.graphics.LinearGradient(0f, 0f, 0f, h, Color.parseColor("#2A1F5E"), Color.parseColor("#2F8F8A"), android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
        // planet with ring
        fill.color = Color.parseColor("#FF8FD2")
        cv.drawCircle(w * 0.2f, h * 0.2f, w * 0.12f, fill)
        stroke.color = Color.parseColor("#FFD9A0"); stroke.strokeWidth = w * 0.012f
        cv.drawOval(RectF(w * 0.2f - w * 0.19f, h * 0.2f - w * 0.04f, w * 0.2f + w * 0.19f, h * 0.2f + w * 0.04f), stroke)
        // ground disc
        fill.color = Color.parseColor("#4DB89A")
        cv.drawOval(RectF(w * -0.1f, gridCy - tileH * 2.6f, w * 1.1f, gridCy + tileH * 2.6f), fill)
        // twinkles
        fill.color = Color.WHITE
        for (i in 0 until 18) {
            val sx = ((i * 7919) % 1000) / 1000f * w
            val sy = ((i * 104729) % 1000) / 1000f * h * 0.3f
            fill.alpha = (120 + 100 * sin(time * 2f + i)).toInt().coerceIn(30, 255)
            cv.drawCircle(sx, sy, w * 0.004f, fill)
        }
        fill.alpha = 255
    }

    private fun diamond(x: Float, y: Float, hw: Float, hh: Float) {
        path.reset()
        path.moveTo(x, y - hh); path.lineTo(x + hw, y); path.lineTo(x, y + hh); path.lineTo(x - hw, y); path.close()
    }

    private fun drawTile(cv: Canvas, x: Float, y: Float, ready: Boolean) {
        val depth = tileH * 0.18f
        diamond(x, y + depth, tileW * 0.5f, tileH * 0.5f)
        fill.color = Color.parseColor("#1F6E6A"); cv.drawPath(path, fill)
        diamond(x, y, tileW * 0.5f, tileH * 0.5f)
        fill.color = Color.parseColor("#3FA39A"); cv.drawPath(path, fill)
        diamond(x, y, tileW * 0.44f, tileH * 0.44f)
        fill.color = Color.parseColor("#5B3E4F"); cv.drawPath(path, fill)
        if (ready) {
            val pulse = 1f + 0.06f * sin(time * 5f)
            stroke.color = Color.parseColor("#FFE24A"); stroke.strokeWidth = unit * 0.18f
            diamond(x, y, tileW * 0.38f * pulse, tileH * 0.38f * pulse)
            cv.drawPath(path, stroke)
        }
    }

    private fun drawPlant(cv: Canvas, p: Int, x: Float, y: Float) {
        val c = CROPS[plotCrop[p]]
        val prog = progress(p)
        val ready = prog >= 1f
        val bob = if (ready) sin(time * 3f + p) * unit * 0.12f else 0f
        val by = y - tileH * 0.05f + bob
        if (prog < 0.3f) {
            drawSprout(cv, x, by, unit * (0.8f + prog * 1.4f), c.color)
        } else {
            val g = (prog - 0.3f) / 0.7f
            val s = unit * (0.45f + 0.55f * g) * (if (ready) 1.05f else 1f)
            when (plotCrop[p]) {
                0 -> drawPaple(cv, x, by, s)
                1 -> drawNamog(cv, x, by, s)
                2 -> drawTarroc(cv, x, by, s)
                3 -> drawMotato(cv, x, by, s)
                else -> drawNolem(cv, x, by, s)
            }
        }
        text.textSize = unit * 0.75f
        text.style = Paint.Style.FILL
        val label = if (ready) "TAP!" else "${secsLeft(p)}s"
        val ly = by - unit * 3.3f
        stroke.color = Color.parseColor("#12102A"); stroke.strokeWidth = unit * 0.25f
        text.color = Color.parseColor("#12102A")
        text.style = Paint.Style.STROKE; text.strokeWidth = unit * 0.25f
        cv.drawText(label, x, ly, text)
        text.style = Paint.Style.FILL
        text.color = if (ready) Color.parseColor("#FFEE55") else Color.parseColor("#D8F2FF")
        cv.drawText(label, x, ly, text)
    }

    private fun drawSprout(cv: Canvas, x: Float, y: Float, s: Float, bud: Int) {
        stroke.color = Color.parseColor("#59D98A"); stroke.strokeWidth = s * 0.14f
        cv.drawLine(x, y, x, y - s * 0.9f, stroke)
        fill.color = Color.parseColor("#59D98A")
        cv.drawOval(RectF(x - s * 0.5f, y - s * 0.95f, x - s * 0.02f, y - s * 0.65f), fill)
        cv.drawOval(RectF(x + s * 0.02f, y - s * 0.95f, x + s * 0.5f, y - s * 0.65f), fill)
        fill.color = bud
        cv.drawCircle(x, y - s * 1.05f, s * 0.2f, fill)
    }

    private fun drawPaple(cv: Canvas, x: Float, y: Float, s: Float) {
        // curling leaf: base -> tip bent through (qx,qy); k = curl direction (+1/-1)
        fun leaf(bx: Float, by: Float, tx: Float, ty: Float, qx: Float, qy: Float, wd: Float, k: Float, col: String, vein: String) {
            val ex = tx - bx
            val ey = ty - by
            val el = kotlin.math.sqrt(ex * ex + ey * ey).coerceAtLeast(0.001f)
            val nx = -ey / el * wd
            val ny = ex / el * wd
            path.reset()
            path.moveTo(bx, by)
            path.quadTo(qx + nx, qy + ny, tx, ty)
            path.quadTo(qx - nx, qy - ny, bx, by)
            path.close()
            fill.color = Color.parseColor(col); cv.drawPath(path, fill)
            stroke.strokeCap = Paint.Cap.ROUND
            path.reset(); path.moveTo(bx, by); path.quadTo(qx, qy, tx, ty)
            stroke.color = Color.parseColor(vein); stroke.strokeWidth = s * 0.06f; cv.drawPath(path, stroke)
            var ddx = tx - qx
            var ddy = ty - qy
            val dl = kotlin.math.sqrt(ddx * ddx + ddy * ddy).coerceAtLeast(0.001f)
            ddx /= dl; ddy /= dl
            val px = -ddy * k
            val py = ddx * k
            path.reset()
            path.moveTo(tx, ty)
            path.cubicTo(tx + ddx * s * 0.3f, ty + ddy * s * 0.3f,
                tx + ddx * s * 0.35f + px * s * 0.4f, ty + ddy * s * 0.35f + py * s * 0.4f,
                tx + ddx * s * 0.1f + px * s * 0.33f, ty + ddy * s * 0.1f + py * s * 0.33f)
            stroke.color = Color.parseColor(col); stroke.strokeWidth = s * 0.15f
            cv.drawPath(path, stroke)
            stroke.strokeCap = Paint.Cap.BUTT
        }

        // apple body with a dimple on top and a small notch at the bottom
        path.reset()
        path.moveTo(x, y - s * 1.7f)
        path.cubicTo(x + s * 0.35f, y - s * 1.98f, x + s * 1.05f, y - s * 1.85f, x + s * 1.05f, y - s * 1.0f)
        path.cubicTo(x + s * 1.05f, y - s * 0.35f, x + s * 0.55f, y, x + s * 0.12f, y - s * 0.05f)
        path.quadTo(x, y - s * 0.12f, x - s * 0.12f, y - s * 0.05f)
        path.cubicTo(x - s * 0.55f, y, x - s * 1.05f, y - s * 0.35f, x - s * 1.05f, y - s * 1.0f)
        path.cubicTo(x - s * 1.05f, y - s * 1.85f, x - s * 0.35f, y - s * 1.98f, x, y - s * 1.7f)
        path.close()
        fill.shader = android.graphics.LinearGradient(
            x, y - s * 1.95f, x, y,
            intArrayOf(Color.parseColor("#6CE0FF"), Color.parseColor("#2FA0F0"), Color.parseColor("#6C46E0")),
            floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        cv.drawPath(path, fill)
        fill.shader = null

        // galaxy sparkles
        val sp = floatArrayOf(-0.6f, -1.2f, -0.3f, -0.8f, 0.1f, -0.55f, 0.5f, -0.9f, -0.7f, -0.5f, 0.3f, -0.25f,
            -0.2f, -0.12f, 0.7f, -0.45f, 0.0f, -1.4f, -0.45f, -1.55f, 0.65f, -1.4f, -0.55f, -0.25f)
        for (i in sp.indices step 2) {
            fill.color = if ((i / 2) % 2 == 0) Color.WHITE else Color.parseColor("#9FF0FF")
            fill.alpha = 210
            cv.drawCircle(x + sp[i] * s, y + sp[i + 1] * s, s * (0.025f + 0.012f * ((i / 2) % 3)), fill)
        }
        // glossy highlights
        fill.color = Color.WHITE
        fill.alpha = 190
        cv.drawOval(RectF(x + s * 0.28f, y - s * 1.5f, x + s * 0.72f, y - s * 1.22f), fill)
        fill.alpha = 150
        cv.drawOval(RectF(x - s * 0.62f, y - s * 1.58f, x - s * 0.36f, y - s * 1.4f), fill)
        fill.alpha = 90
        cv.drawOval(RectF(x - s * 0.95f, y - s * 1.2f, x - s * 0.8f, y - s * 0.6f), fill)
        fill.alpha = 255

        // thick stem ending in a curl
        stroke.strokeCap = Paint.Cap.ROUND
        path.reset()
        path.moveTo(x, y - s * 1.6f)
        path.cubicTo(x - s * 0.05f, y - s * 2.0f, x + s * 0.25f, y - s * 2.25f, x + s * 0.2f, y - s * 2.5f)
        path.cubicTo(x + s * 0.15f, y - s * 2.75f, x - s * 0.18f, y - s * 2.7f, x - s * 0.1f, y - s * 2.5f)
        stroke.color = Color.parseColor("#7A2FD0"); stroke.strokeWidth = s * 0.22f; cv.drawPath(path, stroke)
        stroke.color = Color.parseColor("#B070F0"); stroke.strokeWidth = s * 0.07f; cv.drawPath(path, stroke)
        stroke.strokeCap = Paint.Cap.BUTT

        // two big curled leaves
        val bx = x + s * 0.03f
        val by = y - s * 2.0f
        leaf(bx, by, bx - s * 1.05f, by - s * 0.1f, bx - s * 0.55f, by - s * 0.65f, s * 0.3f, 1f, "#A24DEB", "#D68CFF")
        leaf(bx, by, bx + s * 1.05f, by + s * 0.1f, bx + s * 0.6f, by - s * 0.6f, s * 0.28f, -1f, "#9A3FE6", "#D68CFF")
    }

    private fun drawNamog(cv: Canvas, x: Float, y: Float, s: Float) {
        val rx = s * 1.0f
        val ry = s * 1.05f
        val cy = y - ry
        val body = RectF(x - rx, cy - ry, x + rx, cy + ry)

        // conical spike on the fruit surface; (ux,uy) = position inside the unit circle of the body
        fun spike(ux: Float, uy: Float) {
            val px = x + ux * rx
            val py = cy + uy * ry
            val depth = kotlin.math.sqrt(ux * ux + uy * uy).coerceIn(0.05f, 1f)
            var dx = ux
            var dy = uy
            if (depth < 0.35f) { dx = -0.4f; dy = -0.9f }   // spike facing the viewer: tilt the tip up
            val dl = kotlin.math.sqrt(dx * dx + dy * dy)
            dx /= dl; dy /= dl
            val len = s * (0.16f + 0.42f * depth)
            val hw = s * 0.16f
            val nx = -dy
            val ny = dx
            fill.color = Color.parseColor("#E9772A")
            cv.drawOval(RectF(px - hw * 1.15f, py - hw * 1.05f, px + hw * 1.15f, py + hw * 1.05f), fill)
            val tx = px + dx * len
            val ty = py + dy * len
            path.reset()
            path.moveTo(px + nx * hw, py + ny * hw); path.lineTo(tx, ty); path.lineTo(px - nx * hw, py - ny * hw); path.close()
            fill.color = Color.parseColor("#F7A235"); cv.drawPath(path, fill)
            path.reset()
            path.moveTo(px, py); path.lineTo(tx, ty); path.lineTo(px - nx * hw, py - ny * hw); path.close()
            fill.color = Color.parseColor("#D9692A"); fill.alpha = 200; cv.drawPath(path, fill); fill.alpha = 255
        }

        // curling leaf: base (bx,by) -> tip (tx,ty) bent through control point (qx,qy); k = curl direction (+1/-1)
        fun leaf(bx: Float, by: Float, tx: Float, ty: Float, qx: Float, qy: Float, wd: Float, k: Float, col: String, vein: String) {
            val ex = tx - bx
            val ey = ty - by
            val el = kotlin.math.sqrt(ex * ex + ey * ey).coerceAtLeast(0.001f)
            val nx = -ey / el * wd
            val ny = ex / el * wd
            path.reset()
            path.moveTo(bx, by)
            path.quadTo(qx + nx, qy + ny, tx, ty)
            path.quadTo(qx - nx, qy - ny, bx, by)
            path.close()
            fill.color = Color.parseColor(col); cv.drawPath(path, fill)
            stroke.strokeCap = Paint.Cap.ROUND
            path.reset(); path.moveTo(bx, by); path.quadTo(qx, qy, tx, ty)
            stroke.color = Color.parseColor(vein); stroke.strokeWidth = s * 0.05f; cv.drawPath(path, stroke)
            // curled tip
            var ddx = tx - qx
            var ddy = ty - qy
            val dl = kotlin.math.sqrt(ddx * ddx + ddy * ddy).coerceAtLeast(0.001f)
            ddx /= dl; ddy /= dl
            val px = -ddy * k
            val py = ddx * k
            path.reset()
            path.moveTo(tx, ty)
            path.cubicTo(tx + ddx * s * 0.3f, ty + ddy * s * 0.3f,
                tx + ddx * s * 0.35f + px * s * 0.35f, ty + ddy * s * 0.35f + py * s * 0.35f,
                tx + ddx * s * 0.12f + px * s * 0.3f, ty + ddy * s * 0.12f + py * s * 0.3f)
            stroke.color = Color.parseColor(col); stroke.strokeWidth = s * 0.13f
            cv.drawPath(path, stroke)
            stroke.strokeCap = Paint.Cap.BUTT
        }

        val rim = floatArrayOf(-0.98f, -0.1f, 0.98f, -0.2f, -0.8f, -0.65f, 0.78f, -0.68f, -0.75f, 0.62f, 0.8f, 0.55f, -0.3f, 0.95f, 0.3f, 0.96f, 0f, -1f)
        val front = floatArrayOf(-0.05f, -0.12f, -0.48f, -0.5f, 0.5f, -0.42f, -0.6f, 0.2f, 0.45f, 0.25f, 0.02f, 0.55f, -0.4f, 0.62f, 0.62f, 0.6f)

        // 1) spikes on the outline, behind the body
        for (i in rim.indices step 2) spike(rim[i], rim[i + 1])

        // 2) round body: bright orange on top-left, deep red-orange at the bottom
        fill.shader = android.graphics.RadialGradient(
            x - rx * 0.3f, cy - ry * 0.45f, rx * 1.7f,
            intArrayOf(Color.parseColor("#FFB347"), Color.parseColor("#FF8A2A"), Color.parseColor("#E5432B")),
            floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        cv.drawOval(body, fill)
        fill.shader = null

        // 3) yellow freckles
        val dots = floatArrayOf(-0.3f, -0.7f, 0.2f, -0.35f, -0.75f, -0.2f, 0.7f, -0.05f, -0.2f, 0.1f, 0.4f, 0.45f, -0.55f, 0.5f, 0.05f, 0.8f, 0.75f, 0.4f)
        fill.color = Color.parseColor("#FFD15C"); fill.alpha = 150
        for (i in dots.indices step 2) cv.drawCircle(x + dots[i] * rx, cy + dots[i + 1] * ry, s * (0.05f + 0.025f * ((i / 2) % 3)), fill)
        // soft shine
        fill.color = Color.parseColor("#FFE9B0"); fill.alpha = 70
        cv.drawOval(RectF(x - s * 0.7f, cy - s * 0.85f, x - s * 0.15f, cy - s * 0.4f), fill)
        fill.alpha = 255

        // 4) spikes facing the viewer
        for (i in front.indices step 2) spike(front[i], front[i + 1])

        // 5) leafy tuft with curled tips
        val bx = x + s * 0.05f
        val by = cy - ry * 0.92f
        stroke.color = Color.parseColor("#B5701F"); stroke.strokeWidth = s * 0.24f; stroke.strokeCap = Paint.Cap.ROUND
        cv.drawLine(bx, by + s * 0.15f, bx, by - s * 0.25f, stroke)
        stroke.strokeCap = Paint.Cap.BUTT
        leaf(bx, by, bx - s * 0.5f, by - s * 0.15f, bx - s * 0.3f, by - s * 0.5f, s * 0.16f, -1f, "#C9801F", "#E6A24A")
        leaf(bx, by, bx + s * 1.3f, by + s * 0.15f, bx + s * 1.0f, by - s * 0.9f, s * 0.26f, 1f, "#F0902F", "#FFC070")
        leaf(bx, by, bx - s * 1.5f, by, bx - s * 0.8f, by - s * 1.15f, s * 0.34f, -1f, "#F0572F", "#FF8A5A")
        leaf(bx, by, bx - s * 0.75f, by - s * 1.55f, bx - s * 0.1f, by - s * 1.5f, s * 0.26f, -1f, "#FFA03A", "#FFD08A")
        leaf(bx, by, bx + s * 0.2f, by - s * 1.3f, bx + s * 0.05f, by - s * 0.9f, s * 0.2f, 1f, "#FFB23C", "#FFE0A0")
        leaf(bx, by, bx + s * 1.05f, by - s * 1.2f, bx + s * 0.5f, by - s * 1.5f, s * 0.26f, 1f, "#FFB04A", "#FFDCA0")
    }

    private fun drawTarroc(cv: Canvas, x: Float, y: Float, s: Float) {
        val bx = x
        val by = y - s * 1.85f

        // fern-like stalk: thin curved stem with pairs of leaflets, tip (tx,ty), bend (qx,qy)
        fun stalk(tx: Float, ty: Float, qx: Float, qy: Float, w: Float, pairs: Int) {
            path.reset(); path.moveTo(bx, by); path.quadTo(qx, qy, tx, ty)
            stroke.strokeCap = Paint.Cap.ROUND
            stroke.color = Color.parseColor("#1D8C8C"); stroke.strokeWidth = s * w
            cv.drawPath(path, stroke)
            stroke.strokeCap = Paint.Cap.BUTT
            for (i in 1..pairs) {
                val t = 0.3f + 0.7f * i / pairs
                val u = 1f - t
                val px = u * u * bx + 2f * u * t * qx + t * t * tx
                val py = u * u * by + 2f * u * t * qy + t * t * ty
                val dx = 2f * u * (qx - bx) + 2f * t * (tx - qx)
                val dy = 2f * u * (qy - by) + 2f * t * (ty - qy)
                val ang = kotlin.math.atan2(dy, dx) * 57.29578f
                val size = s * (0.34f - 0.12f * t)
                for (side in -1..1 step 2) {
                    cv.save()
                    cv.translate(px, py)
                    cv.rotate(ang + side * 50f)
                    fill.color = Color.parseColor(if ((i + side) % 2 == 0) "#52C9C2" else "#36B0AB")
                    cv.drawOval(RectF(0f, -size * 0.24f, size, size * 0.24f), fill)
                    cv.restore()
                }
            }
            val ang = kotlin.math.atan2(ty - qy, tx - qx) * 57.29578f
            cv.save()
            cv.translate(tx, ty)
            cv.rotate(ang)
            fill.color = Color.parseColor("#6FE0D8")
            cv.drawOval(RectF(-s * 0.1f, -s * 0.09f, s * 0.3f, s * 0.09f), fill)
            cv.restore()
        }

        // 1) teal leaves, drawn first so the crown of the body overlaps their bases
        stalk(bx - s * 1.15f, by + s * 0.1f, bx - s * 0.6f, by - s * 0.7f, 0.11f, 4)
        stalk(bx + s * 0.95f, by - s * 0.45f, bx + s * 0.55f, by - s * 0.8f, 0.11f, 4)
        stalk(bx - s * 0.55f, by - s * 1.05f, bx - s * 0.35f, by - s * 0.55f, 0.11f, 4)
        stalk(bx + s * 0.35f, by - s * 1.15f, bx + s * 0.05f, by - s * 0.65f, 0.12f, 5)

        // 2) crystal carrot body
        val body = android.graphics.Path()
        body.moveTo(x - s * 0.7f, y - s * 1.95f)
        body.quadTo(x, y - s * 2.1f, x + s * 0.7f, y - s * 1.95f)
        body.cubicTo(x + s * 0.95f, y - s * 1.7f, x + s * 0.9f, y - s * 1.0f, x + s * 0.45f, y - s * 0.45f)
        body.quadTo(x + s * 0.15f, y - s * 0.1f, x, y)
        body.quadTo(x - s * 0.15f, y - s * 0.1f, x - s * 0.45f, y - s * 0.45f)
        body.cubicTo(x - s * 0.9f, y - s * 1.0f, x - s * 0.95f, y - s * 1.7f, x - s * 0.7f, y - s * 1.95f)
        body.close()
        fill.shader = android.graphics.LinearGradient(
            x - s, y, x + s, y,
            intArrayOf(Color.parseColor("#E83CC8"), Color.parseColor("#FF6AE6"), Color.parseColor("#C026B0")),
            floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP
        )
        cv.drawPath(body, fill)
        fill.shader = null

        // 3) crystal facets clipped to the body
        fun poly(pts: FloatArray, col: String, alpha: Int) {
            path.reset()
            path.moveTo(x + pts[0] * s, y + pts[1] * s)
            for (i in 2 until pts.size step 2) path.lineTo(x + pts[i] * s, y + pts[i + 1] * s)
            path.close()
            fill.color = Color.parseColor(col); fill.alpha = alpha
            cv.drawPath(path, fill)
            fill.alpha = 255
            stroke.color = Color.parseColor("#FFE3FA"); stroke.strokeWidth = s * 0.035f
            stroke.alpha = 190
            cv.drawPath(path, stroke)
            stroke.alpha = 255
        }
        cv.save()
        cv.clipPath(body)
        poly(floatArrayOf(-1f, -2.1f, -0.2f, -1.3f, -1f, -0.9f), "#FFFFFF", 70)
        poly(floatArrayOf(-0.2f, -1.3f, 0.5f, -2.1f, 1f, -2.1f, 1f, -1.1f), "#B01E9C", 90)
        poly(floatArrayOf(-0.2f, -1.3f, 1f, -1.1f, 0.3f, -0.5f), "#FF9AF0", 120)
        poly(floatArrayOf(-1f, -0.9f, -0.2f, -1.3f, 0.3f, -0.5f, -0.4f, -0.3f), "#B01E9C", 80)
        poly(floatArrayOf(0.3f, -0.5f, 1f, -1.1f, 0.2f, 0.05f), "#FFFFFF", 60)
        poly(floatArrayOf(-0.4f, -0.3f, 0.3f, -0.5f, 0f, 0.05f), "#8A1480", 100)
        // soft shine on the left edge
        fill.color = Color.WHITE; fill.alpha = 70
        cv.drawOval(RectF(x - s * 0.82f, y - s * 1.75f, x - s * 0.6f, y - s * 0.95f), fill)
        fill.alpha = 255
        cv.restore()
    }

    private fun drawMotato(cv: Canvas, x: Float, y: Float, s: Float) {
        fill.color = Color.parseColor("#E23B3F")
        cv.drawOval(RectF(x - s * 1.05f, y - s * 1.9f, x + s * 1.05f, y), fill)
        fill.color = Color.parseColor("#4CD964")
        for (i in 0 until 5) {
            val a = i * (2 * PI / 5).toFloat()
            cv.drawOval(RectF(x + cos(a) * s * 0.4f - s * 0.3f, y - s * 1.9f + sin(a) * s * 0.12f - s * 0.12f,
                x + cos(a) * s * 0.4f + s * 0.3f, y - s * 1.9f + sin(a) * s * 0.12f + s * 0.12f), fill)
        }
        fill.color = Color.WHITE
        cv.drawCircle(x, y - s * 1.0f, s * 0.42f, fill)
        fill.color = Color.parseColor("#1A0B2E")
        cv.drawCircle(x + sin(time * 1.5f) * s * 0.12f, y - s * 1.0f, s * 0.2f, fill)
        fill.color = Color.WHITE
        cv.drawCircle(x + sin(time * 1.5f) * s * 0.12f + s * 0.07f, y - s * 1.07f, s * 0.06f, fill)
    }

    private fun drawNolem(cv: Canvas, x: Float, y: Float, s: Float) {
        fill.color = Color.parseColor("#3FC27A")
        cv.drawOval(RectF(x - s * 1.1f, y - s * 1.9f, x + s * 1.1f, y), fill)
        fill.color = Color.parseColor("#5FFFFF")
        val dots = arrayOf(floatArrayOf(-0.5f, -1.4f), floatArrayOf(0.4f, -1.5f), floatArrayOf(0.0f, -0.9f), floatArrayOf(-0.7f, -0.6f), floatArrayOf(0.7f, -0.7f), floatArrayOf(0.1f, -0.3f))
        for (d in dots) cv.drawCircle(x + d[0] * s, y + d[1] * s * 0.95f, s * 0.12f, fill)
        stroke.color = Color.parseColor("#7A5A33"); stroke.strokeWidth = s * 0.12f
        cv.drawLine(x, y - s * 1.9f, x, y - s * 2.15f, stroke)
        fill.color = Color.parseColor("#C8FF8A")
        for (i in 0 until 5) {
            val a = time * 1.3f + i * (2 * PI / 5).toFloat()
            cv.drawCircle(x + cos(a) * s * 1.5f, y - s * 2.1f + sin(a) * s * 0.35f + sin(time * 3f + i) * s * 0.1f, s * 0.08f, fill)
        }
    }

    private fun updateEffects(cv: Canvas, dt: Float) {
        val si = sparks.iterator()
        while (si.hasNext()) {
            val s = si.next()
            s.life -= dt; s.x += s.vx * dt; s.y += s.vy * dt; s.vy += unit * 12f * dt
            if (s.life <= 0f) { si.remove(); continue }
            fill.color = s.color; fill.alpha = (255 * (s.life / 0.8f)).toInt().coerceIn(0, 255)
            cv.drawCircle(s.x, s.y, unit * 0.14f, fill)
        }
        fill.alpha = 255
        val fi = floats.iterator()
        while (fi.hasNext()) {
            val f = fi.next()
            f.age += dt; f.y -= unit * 1.6f * dt
            if (f.age > 1.2f) { fi.remove(); continue }
            text.textSize = unit * 0.8f
            text.style = Paint.Style.STROKE; text.strokeWidth = unit * 0.25f
            text.color = Color.parseColor("#12102A"); text.alpha = (255 * (1.2f - f.age) / 1.2f).toInt().coerceIn(0, 255)
            cv.drawText(f.text, f.x, f.y, text)
            text.style = Paint.Style.FILL
            text.color = f.color; text.alpha = (255 * (1.2f - f.age) / 1.2f).toInt().coerceIn(0, 255)
            cv.drawText(f.text, f.x, f.y, text)
        }
        text.alpha = 255
    }

    private fun panel(cv: Canvas, r: RectF, bg: String, border: String, bw: Float, radius: Float) {
        fill.color = Color.parseColor(bg); cv.drawRoundRect(r, radius, radius, fill)
        stroke.color = Color.parseColor(border); stroke.strokeWidth = bw; cv.drawRoundRect(r, radius, radius, stroke)
    }

    private fun label(cv: Canvas, s: String, x: Float, y: Float, size: Float, color: String, align: Paint.Align = Paint.Align.CENTER) {
        text.style = Paint.Style.FILL; text.textSize = size; text.textAlign = align
        text.color = Color.parseColor(color)
        cv.drawText(s, x, y, text)
        text.textAlign = Paint.Align.CENTER
    }

    private fun drawHud(cv: Canvas) {
        val top = RectF(w * 0.03f, h * 0.015f, w * 0.97f, h * 0.115f)
        panel(cv, top, "#D0121033", "#99806BE6", 3f, 28f)
        label(cv, "Coins: $coins", w * 0.06f, h * 0.056f, w * 0.065f, "#FFE066", Paint.Align.LEFT)
        // harvest all
        val n = readyCount()
        fill.color = if (n > 0) Color.parseColor("#F2B327") else Color.parseColor("#4A4A62")
        cv.drawRoundRect(harvestAllRect, 24f, 24f, fill)
        label(cv, if (n > 0) "HARVEST ALL ($n)" else "HARVEST ALL", harvestAllRect.centerX(), harvestAllRect.centerY() + w * 0.017f, w * 0.045f, if (n > 0) "#3A2300" else "#B5B5C8")
        // level + xp bar
        label(cv, "Lv $level   XP $xp/${xpNeed(level)}", w * 0.06f, h * 0.099f, w * 0.042f, "#B4FFE0", Paint.Align.LEFT)
        val bar = RectF(w * 0.52f, h * 0.088f, w * 0.94f, h * 0.1f)
        fill.color = Color.parseColor("#26264D"); cv.drawRoundRect(bar, 14f, 14f, fill)
        fill.color = Color.parseColor("#66F2BF")
        cv.drawRoundRect(RectF(bar.left, bar.top, bar.left + bar.width() * (xp / xpNeed(level).toFloat()).coerceIn(0.02f, 1f), bar.bottom), 14f, 14f, fill)
    }

    private fun drawCropBar(cv: Canvas) {
        if (toastLeft > 0f) {
            text.textSize = w * 0.05f
            text.style = Paint.Style.STROKE; text.strokeWidth = w * 0.012f
            text.color = Color.parseColor("#0D0A22"); text.alpha = (255 * min(1f, toastLeft * 2f)).toInt()
            cv.drawText(toast, w / 2f, h * 0.805f, text)
            text.style = Paint.Style.FILL
            text.color = Color.WHITE; text.alpha = (255 * min(1f, toastLeft * 2f)).toInt()
            cv.drawText(toast, w / 2f, h * 0.805f, text)
            text.alpha = 255
        }
        for (i in CROPS.indices) {
            val c = CROPS[i]
            val r = cropRects[i]
            val isSel = i == selected
            val ok = unlocked(i)
            fill.color = if (isSel) Color.parseColor("#44487F") else Color.parseColor("#24264C")
            cv.drawRoundRect(r, 26f, 26f, fill)
            stroke.color = if (ok) c.color else Color.parseColor("#55557A")
            stroke.strokeWidth = if (isSel) 9f else 3f
            cv.drawRoundRect(r, 26f, 26f, stroke)
            fill.color = if (ok) c.color else Color.parseColor("#55557A")
            cv.drawCircle(r.centerX(), r.top + r.height() * 0.3f, r.width() * 0.17f, fill)
            label(cv, c.name, r.centerX(), r.top + r.height() * 0.66f, r.width() * 0.2f, if (ok) "#FFFFFF" else "#9A9AB5")
            label(cv, if (ok) "${c.cost} coins" else "Lv ${c.level}", r.centerX(), r.top + r.height() * 0.88f, r.width() * 0.17f, if (ok) "#FFE066" else "#9A9AB5")
        }
    }
}
