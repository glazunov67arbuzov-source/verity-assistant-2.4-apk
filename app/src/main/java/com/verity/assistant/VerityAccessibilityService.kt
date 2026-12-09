package com.verity.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class VerityAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: VerityAccessibilityService? = null
    }

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    var isOsuReacting = false
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        isOsuReacting = false
        handler.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
    }

    fun describeScreen(): String {
        val dm = resources.displayMetrics
        val root = rootInActiveWindow ?: return "Screen: ${dm.widthPixels}x${dm.heightPixels}"
        val lines = mutableListOf<String>()
        lines.add("Screen: ${dm.widthPixels}x${dm.heightPixels}, Package: ${root.packageName ?: "unknown"}")
        collectNodes(root, lines, 0)
        return lines.take(56).joinToString("\n")
    }

    private fun collectNodes(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int) {
        if (node == null || out.size >= 56 || depth > 15) return
        val txt = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val label = if (txt.isNotEmpty()) txt else desc
        val interesting = label.isNotEmpty() || node.isEditable || node.isClickable
        if (interesting && (node.isClickable || node.isEditable || node.isScrollable || txt.length <= 80)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                val cx = rect.centerX()
                val cy = rect.centerY()
                val kind = when {
                    node.isEditable -> "input"
                    node.isClickable -> "btn"
                    node.isScrollable -> "scroll"
                    else -> "text"
                }
                val safeLabel = label.replace("\n", " ").take(60)
                if (safeLabel.isNotEmpty() || node.isEditable) {
                    out.add("[$kind] '$safeLabel' @($cx,$cy) [${rect.left},${rect.top},${rect.right},${rect.bottom}]")
                }
            }
        }
        for (i in 0 until node.childCount) {
            collectNodes(node.getChild(i), out, depth + 1)
        }
    }

    fun captureScreenshotBase64(callback: (String?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(null)
            return
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                ContextCompat.getMainExecutor(this),
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hwBmp = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            screenshot.hardwareBuffer.close()
                            if (hwBmp == null) {
                                callback(null)
                                return
                            }
                            val softBmp: Bitmap? = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
                            hwBmp.recycle()
                            if (softBmp == null) {
                                callback(null)
                                return
                            }
                            val maxW = 720
                            val scale = if (softBmp.width > maxW) maxW.toFloat() / softBmp.width else 1f
                            val scaled = Bitmap.createScaledBitmap(
                                softBmp,
                                (softBmp.width * scale).toInt(),
                                (softBmp.height * scale).toInt(),
                                true
                            )
                            softBmp.recycle()
                            val baos = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                            scaled.recycle()
                            callback(Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP))
                        } catch (_: Exception) {
                            callback(null)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        callback(null)
                    }
                }
            )
        } catch (_: Exception) {
            callback(null)
        }
    }

    fun startOsuReactionLoop(onStatus: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onStatus("Авто-реакция osu! требует Android 11+")
            return
        }
        if (isOsuReacting) {
            onStatus("Авто-реакция osu! уже работает! Скажи «стоп» чтобы выключить.")
            return
        }
        isOsuReacting = true
        onStatus("Включила реакцию на экран osu! 🎮 Слежу за кругами...")
        scheduleOsuFrame(150L)
    }

    fun stopOsuReactionLoop() {
        isOsuReacting = false
    }

    private fun scheduleOsuFrame(delayMs: Long) {
        if (!isOsuReacting) return
        handler.postDelayed({ runOsuFrame() }, delayMs)
    }

    private fun runOsuFrame() {
        if (!isOsuReacting || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                ContextCompat.getMainExecutor(this),
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        if (!isOsuReacting) {
                            screenshot.hardwareBuffer.close()
                            return
                        }
                        try {
                            val hwBmp = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            screenshot.hardwareBuffer.close()
                            if (hwBmp != null) {
                                val softBmp = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
                                hwBmp.recycle()
                                if (softBmp != null) {
                                    detectAndTapOsuCircles(softBmp)
                                    softBmp.recycle()
                                }
                            }
                        } catch (_: Exception) {}
                        scheduleOsuFrame(340L)
                    }

                    override fun onFailure(errorCode: Int) {
                        // Error 3 = interval too short, wait slightly longer
                        scheduleOsuFrame(450L)
                    }
                }
            )
        } catch (_: Exception) {
            scheduleOsuFrame(500L)
        }
    }

    private fun detectAndTapOsuCircles(bmp: Bitmap) {
        val targetW = 160
        val targetH = ((bmp.height.toFloat() / bmp.width) * targetW).toInt().coerceAtLeast(90)
        val small = Bitmap.createScaledBitmap(bmp, targetW, targetH, false)
        val pixels = IntArray(targetW * targetH)
        small.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        small.recycle()

        val yStart = (targetH * 0.12f).toInt()
        val yEnd = (targetH * 0.88f).toInt()
        val xStart = (targetW * 0.05f).toInt()
        val xEnd = (targetW * 0.95f).toInt()

        val gridCols = 16
        val gridRows = 12
        val cellScores = IntArray(gridCols * gridRows)
        val cellSumX = IntArray(gridCols * gridRows)
        val cellSumY = IntArray(gridCols * gridRows)

        for (y in yStart until yEnd) {
            val rowOff = y * targetW
            val gr = ((y - yStart) * gridRows / (yEnd - yStart).coerceAtLeast(1)).coerceIn(0, gridRows - 1)
            for (x in xStart until xEnd) {
                val px = pixels[rowOff + x]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val sat = maxC - minC
                // Яркие насыщенные ноты/круги osu! на затемнённом фоне
                if (maxC >= 165 && sat >= 75) {
                    val gc = ((x - xStart) * gridCols / (xEnd - xStart).coerceAtLeast(1)).coerceIn(0, gridCols - 1)
                    val idx = gr * gridCols + gc
                    cellScores[idx]++
                    cellSumX[idx] += x
                    cellSumY[idx] += y
                }
            }
        }

        // Выбираем до 2 самых ярких удалённых кластеров
        val candidates = mutableListOf<Triple<Int, Float, Float>>()
        for (idx in cellScores.indices) {
            val cnt = cellScores[idx]
            if (cnt >= 4) {
                val avgX = cellSumX[idx].toFloat() / cnt
                val avgY = cellSumY[idx].toFloat() / cnt
                val sx = (avgX / targetW) * resources.displayMetrics.widthPixels
                val sy = (avgY / targetH) * resources.displayMetrics.heightPixels
                candidates.add(Triple(cnt, sx, sy))
            }
        }
        candidates.sortByDescending { it.first }

        val tapped = mutableListOf<Pair<Float, Float>>()
        for ((_, sx, sy) in candidates) {
            if (tapped.none { abs(it.first - sx) < 90f && abs(it.second - sy) < 90f }) {
                tapped.add(Pair(sx, sy))
                if (tapped.size >= 2) break
            }
        }

        tapped.forEachIndexed { i, pt ->
            handler.postDelayed({
                if (isOsuReacting) dispatchTap(pt.first, pt.second)
            }, i * 75L)
        }
    }

    private fun toScreenX(x: Float, normalized: Boolean): Float {
        val dm = resources.displayMetrics
        val px = if (normalized) (x / 1000f) * dm.widthPixels else x
        return px.coerceIn(1f, (dm.widthPixels - 1).toFloat())
    }

    private fun toScreenY(y: Float, normalized: Boolean): Float {
        val dm = resources.displayMetrics
        val py = if (normalized) (y / 1000f) * dm.heightPixels else y
        return py.coerceIn(1f, (dm.heightPixels - 1).toFloat())
    }

    fun tapTarget(target: String, x: Int, y: Int, normalized: Boolean = false): Boolean {
        val root = rootInActiveWindow
        if (root != null && target.isNotBlank()) {
            val matched = findBestNodeByText(root, target)
            if (matched != null) {
                val clickTarget = findClickableSelfOrParent(matched)
                if (clickTarget != null && clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
                val r = Rect()
                matched.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    return dispatchTap(r.centerX().toFloat(), r.centerY().toFloat())
                }
            }
        }
        if (x > 0 && y > 0) {
            return dispatchTap(toScreenX(x.toFloat(), normalized), toScreenY(y.toFloat(), normalized))
        }
        return false
    }

    fun longPress(target: String, x: Int, y: Int, durationMs: Long, normalized: Boolean = false): Boolean {
        val dur = durationMs.coerceIn(300L, 60000L)
        var px = if (x > 0) toScreenX(x.toFloat(), normalized) else resources.displayMetrics.widthPixels / 2f
        var py = if (y > 0) toScreenY(y.toFloat(), normalized) else resources.displayMetrics.heightPixels / 2f

        val root = rootInActiveWindow
        if (root != null && target.isNotBlank()) {
            val matched = findBestNodeByText(root, target)
            if (matched != null) {
                val r = Rect()
                matched.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    px = r.centerX().toFloat()
                    py = r.centerY().toFloat()
                }
            }
        }
        val path = Path().apply { moveTo(px, py) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, dur))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350L, normalized: Boolean = true): Boolean {
        val sx1 = toScreenX(x1, normalized)
        val sy1 = toScreenY(y1, normalized)
        val sx2 = toScreenX(x2, normalized)
        val sy2 = toScreenY(y2, normalized)
        val path = Path().apply {
            moveTo(sx1, sy1)
            lineTo(sx2, sy2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(80L, 5000L)))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun scrollDirection(direction: String): Boolean {
        return when (direction.lowercase()) {
            "down" -> swipe(500f, 780f, 500f, 250f, 380L, true)
            "up" -> swipe(500f, 250f, 500f, 780f, 380L, true)
            "left" -> swipe(820f, 500f, 180f, 500f, 350L, true)
            "right" -> swipe(180f, 500f, 820f, 500f, 350L, true)
            else -> swipe(500f, 780f, 500f, 250f, 380L, true)
        }
    }

    private fun findClickableSelfOrParent(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var curr = node
        var steps = 0
        while (curr != null && steps < 4) {
            if (curr.isClickable) return curr
            curr = curr.parent
            steps++
        }
        return null
    }

    private fun findBestNodeByText(root: AccessibilityNodeInfo, target: String): AccessibilityNodeInfo? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16) return
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            var score = 0
            if (t.equals(target, ignoreCase = true) || d.equals(target, ignoreCase = true)) {
                score = 100
            } else if (t.startsWith(target, ignoreCase = true) || d.startsWith(target, ignoreCase = true)) {
                score = 60
            } else if (t.contains(target, ignoreCase = true) || d.contains(target, ignoreCase = true)) {
                score = 30
            }
            if (score > 0) {
                if (node.isClickable || node.isEditable) score += 25
                else if (findClickableSelfOrParent(node) != null) score += 15
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0 && score > bestScore) {
                    bestScore = score
                    bestNode = node
                }
            }
            for (i in 0 until node.childCount) {
                visit(node.getChild(i), depth + 1)
            }
        }
        visit(root, 0)
        return bestNode
    }

    fun dispatchTap(x: Float, y: Float): Boolean {
        val dm = resources.displayMetrics
        val cx = x.coerceIn(1f, (dm.widthPixels - 1).toFloat())
        val cy = y.coerceIn(1f, (dm.heightPixels - 1).toFloat())
        val path = Path().apply { moveTo(cx, cy) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun typeText(text: String, submit: Boolean = false): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root) ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("VerityText", text))
            ok = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        if (submit) {
            handler.postDelayed({ pressEnter() }, 250L)
        }
        return ok
    }

    fun pressEnter(): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
        if (target != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return true
            }
        }
        val searchBtns = listOf("Поиск", "Search", "Go", "Найти", "Отправить", "Enter")
        for (btnName in searchBtns) {
            val btn = findBestNodeByText(root, btnName)
            if (btn != null && btn.isClickable) {
                if (btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
        }
        return false
    }

    fun performGlobal(actionName: String): Boolean {
        return when (actionName.lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } else {
                false
            }
            else -> false
        }
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val res = findFirstEditable(node.getChild(i))
            if (res != null) return res
        }
        return null
    }

    fun osuPlaySequence(actions: JSONArray?) {
        val dm = resources.displayMetrics
        if (actions == null || actions.length() == 0) {
            val demoPts = listOf(
                Pair(dm.widthPixels * 0.35f, dm.heightPixels * 0.45f),
                Pair(dm.widthPixels * 0.65f, dm.heightPixels * 0.45f),
                Pair(dm.widthPixels * 0.50f, dm.heightPixels * 0.60f),
                Pair(dm.widthPixels * 0.35f, dm.heightPixels * 0.45f)
            )
            demoPts.forEachIndexed { idx, pt ->
                handler.postDelayed({ dispatchTap(pt.first, pt.second) }, idx * 140L)
            }
            return
        }

        for (i in 0 until actions.length()) {
            val item = actions.optJSONObject(i) ?: continue
            val delay = item.optLong("delay_ms", i * 160L).coerceIn(0L, 15000L)
            val type = item.optString("type", "tap")
            handler.postDelayed({
                if (type == "slider") {
                    val x1 = item.optDouble("x1", 300.0).toFloat()
                    val y1 = item.optDouble("y1", 500.0).toFloat()
                    val x2 = item.optDouble("x2", 700.0).toFloat()
                    val y2 = item.optDouble("y2", 500.0).toFloat()
                    val dur = item.optLong("duration_ms", 300L)
                    swipe(x1, y1, x2, y2, dur, true)
                } else {
                    val tx = item.optDouble("x", 500.0).toFloat()
                    val ty = item.optDouble("y", 500.0).toFloat()
                    val norm = tx <= 1000f && ty <= 1000f
                    dispatchTap(toScreenX(tx, norm), toScreenY(ty, norm))
                }
            }, delay)
        }
    }

    fun drawShape(
        shape: String,
        strokesList: List<List<Pair<Float, Float>>>? = null,
        normalized: Boolean = true
    ) {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels / 2f
        val r = dm.widthPixels * 0.28f

        val strokes = mutableListOf<Path>()

        if (!strokesList.isNullOrEmpty()) {
            for (poly in strokesList) {
                if (poly.size < 2) continue
                val p = Path()
                p.moveTo(toScreenX(poly[0].first, normalized), toScreenY(poly[0].second, normalized))
                for (i in 1 until poly.size) {
                    p.lineTo(toScreenX(poly[i].first, normalized), toScreenY(poly[i].second, normalized))
                }
                strokes.add(p)
            }
        } else {
            when (shape.lowercase()) {
                "cat" -> {
                    strokes.add(circlePath(cx, cy, r * 0.85f))
                    strokes.add(polyPath(listOf(cx - r * 0.65f to cy - r * 0.55f, cx - r * 0.78f to cy - r * 1.2f, cx - r * 0.2f to cy - r * 0.82f)))
                    strokes.add(polyPath(listOf(cx + r * 0.65f to cy - r * 0.55f, cx + r * 0.78f to cy - r * 1.2f, cx + r * 0.2f to cy - r * 0.82f)))
                    strokes.add(circlePath(cx - r * 0.32f, cy - r * 0.15f, r * 0.1f))
                    strokes.add(circlePath(cx + r * 0.32f, cy - r * 0.15f, r * 0.1f))
                    strokes.add(polyPath(listOf(cx - r * 0.1f to cy + r * 0.1f, cx + r * 0.1f to cy + r * 0.1f, cx to cy + r * 0.22f, cx - r * 0.1f to cy + r * 0.1f)))
                    strokes.add(polyPath(listOf(cx - r * 1.05f to cy + r * 0.05f, cx - r * 0.45f to cy + r * 0.15f)))
                    strokes.add(polyPath(listOf(cx - r * 1.05f to cy + r * 0.28f, cx - r * 0.45f to cy + r * 0.25f)))
                    strokes.add(polyPath(listOf(cx + r * 1.05f to cy + r * 0.05f, cx + r * 0.45f to cy + r * 0.15f)))
                    strokes.add(polyPath(listOf(cx + r * 1.05f to cy + r * 0.28f, cx + r * 0.45f to cy + r * 0.25f)))
                }
                "house" -> {
                    strokes.add(polyPath(listOf(cx - r * 0.8f to cy - r * 0.1f, cx + r * 0.8f to cy - r * 0.1f, cx + r * 0.8f to cy + r * 0.9f, cx - r * 0.8f to cy + r * 0.9f, cx - r * 0.8f to cy - r * 0.1f)))
                    strokes.add(polyPath(listOf(cx - r * 0.95f to cy - r * 0.1f, cx to cy - r * 0.9f, cx + r * 0.95f to cy - r * 0.1f)))
                    strokes.add(polyPath(listOf(cx - r * 0.22f to cy + r * 0.9f, cx - r * 0.22f to cy + r * 0.35f, cx + r * 0.22f to cy + r * 0.35f, cx + r * 0.22f to cy + r * 0.9f)))
                    strokes.add(polyPath(listOf(cx - r * 0.58f to cy + r * 0.15f, cx - r * 0.35f to cy + r * 0.15f, cx - r * 0.35f to cy + r * 0.38f, cx - r * 0.58f to cy + r * 0.38f, cx - r * 0.58f to cy + r * 0.15f)))
                }
                "flower" -> {
                    strokes.add(circlePath(cx, cy, r * 0.25f))
                    for (k in 0 until 6) {
                        val ang = Math.toRadians((k * 60).toDouble())
                        strokes.add(circlePath(cx + (r * 0.52f * cos(ang)).toFloat(), cy + (r * 0.52f * sin(ang)).toFloat(), r * 0.28f))
                    }
                    strokes.add(polyPath(listOf(cx to cy + r * 0.25f, cx to cy + r * 1.25f)))
                }
                "tree" -> {
                    strokes.add(polyPath(listOf(cx to cy - r * 1.0f, cx - r * 0.6f to cy - r * 0.2f, cx + r * 0.6f to cy - r * 0.2f, cx to cy - r * 1.0f)))
                    strokes.add(polyPath(listOf(cx to cy - r * 0.45f, cx - r * 0.85f to cy + r * 0.45f, cx + r * 0.85f to cy + r * 0.45f, cx to cy - r * 0.45f)))
                    strokes.add(polyPath(listOf(cx - r * 0.18f to cy + r * 0.45f, cx - r * 0.18f to cy + r * 1.0f, cx + r * 0.18f to cy + r * 1.0f, cx + r * 0.18f to cy + r * 0.45f)))
                }
                "crown" -> {
                    strokes.add(polyPath(listOf(cx - r * 0.85f to cy + r * 0.45f, cx - r * 0.85f to cy - r * 0.45f, cx - r * 0.4f to cy, cx to cy - r * 0.65f, cx + r * 0.4f to cy, cx + r * 0.85f to cy - r * 0.45f, cx + r * 0.85f to cy + r * 0.45f, cx - r * 0.85f to cy + r * 0.45f)))
                }
                "heart" -> {
                    val p = Path()
                    for (t in 0..360 step 8) {
                        val rad = Math.toRadians(t.toDouble())
                        val hx = 16.0 * Math.pow(sin(rad), 3.0)
                        val hy = -(13.0 * cos(rad) - 5.0 * cos(2 * rad) - 2.0 * cos(3 * rad) - cos(4 * rad))
                        val px = cx + (hx / 16.0f).toFloat() * r
                        val py = cy + (hy / 16.0f).toFloat() * r
                        if (t == 0) p.moveTo(px, py) else p.lineTo(px, py)
                    }
                    strokes.add(p)
                }
                "star" -> {
                    val pts = mutableListOf<Pair<Float, Float>>()
                    for (i in 0..10) {
                        val angle = Math.toRadians((i * 36 - 90).toDouble())
                        val rad = if (i % 2 == 0) r else r * 0.42f
                        pts.add(Pair(cx + (rad * cos(angle)).toFloat(), cy + (rad * sin(angle)).toFloat()))
                    }
                    strokes.add(polyPath(pts))
                }
                "circle" -> strokes.add(circlePath(cx, cy, r))
                else -> {
                    strokes.add(circlePath(cx, cy, r))
                    strokes.add(circlePath(cx - r * 0.35f, cy - r * 0.25f, r * 0.1f))
                    strokes.add(circlePath(cx + r * 0.35f, cy - r * 0.25f, r * 0.1f))
                    val smile = Path()
                    for (deg in 20..160 step 10) {
                        val rad = Math.toRadians(deg.toDouble())
                        val px = cx + (r * 0.52f * cos(rad)).toFloat()
                        val py = cy + (r * 0.48f * sin(rad)).toFloat()
                        if (deg == 20) smile.moveTo(px, py) else smile.lineTo(px, py)
                    }
                    strokes.add(smile)
                }
            }
        }

        if (strokes.isEmpty()) return
        val maxSimultaneous = 8
        for (startIdx in strokes.indices step maxSimultaneous) {
            val chunk = strokes.subList(startIdx, minOf(startIdx + maxSimultaneous, strokes.size))
            val delay = (startIdx / maxSimultaneous) * 1450L
            handler.postDelayed({
                val builder = GestureDescription.Builder()
                chunk.forEachIndexed { idx, path ->
                    builder.addStroke(GestureDescription.StrokeDescription(path, idx * 90L, 1000L))
                }
                dispatchGesture(builder.build(), null, null)
            }, delay)
        }
    }

    private fun circlePath(cx: Float, cy: Float, r: Float): Path {
        val p = Path()
        for (deg in 0..360 step 15) {
            val rad = Math.toRadians(deg.toDouble())
            val px = cx + (r * cos(rad)).toFloat()
            val py = cy + (r * sin(rad)).toFloat()
            if (deg == 0) p.moveTo(px, py) else p.lineTo(px, py)
        }
        return p
    }

    private fun polyPath(pts: List<Pair<Float, Float>>): Path {
        val p = Path()
        if (pts.isEmpty()) return p
        p.moveTo(pts[0].first, pts[0].second)
        for (i in 1 until pts.size) {
            p.lineTo(pts[i].first, pts[i].second)
        }
        return p
    }
}
