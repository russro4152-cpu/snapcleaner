package com.example.snapcleaner

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale
import kotlin.random.Random

class SnapchatCleanerService : AccessibilityService() {

    enum class Mode {
        SCROLLING_TO_BOTTOM,
        CLEANING_FROM_BOTTOM
    }

    private val trLocale = Locale("tr", "TR")
    private val handler = Handler(Looper.getMainLooper())
    private var tickScheduled = false
    private var lastScrollSignature = ""
    private var unchangedScrollCount = 0
    private var lastClickTimeMs = 0L
    private var minCooldownMs = 900L
    private var waitingForListReturn = false
    private var waitForListTicks = 0
    private var chatOpenTicks = 0
    private var exitingSheet2A = false

    companion object {
        private const val TAG = "SnapCleaner"
        private const val SNAP_PACKAGE = "com.snapchat.android"

        @Volatile
        var isRunning = false

        @Volatile
        var removedCount = 0

        @Volatile
        private var mode = Mode.SCROLLING_TO_BOTTOM

        @Volatile
        private var instance: SnapchatCleanerService? = null

        fun start() {
            mode = Mode.SCROLLING_TO_BOTTOM
            removedCount = 0
            isRunning = true
            instance?.resetStateAndStartLoop()
        }

        fun stop() {
            isRunning = false
            instance?.stopLoop()
        }

        fun modeLabel(): String = when (mode) {
            Mode.SCROLLING_TO_BOTTOM -> "En alta iniliyor"
            Mode.CLEANING_FROM_BOTTOM -> "Alttan engelleniyor"
        }
    }

    // Listede kişi adı sanılmaması için yoksayılan metinler
    private val ignoredContains = listOf(
        "son eklenenler", "recently added", "arkadaş ekle", "add friends",
        "hızlı ekle", "quick add", "sohbet", "hikayeler", "stories",
        "spotlight", "harita", "abonelikler", "beni ekleyenler", "added me",
        "yoksay", "kabul et", "bildir", "şikayet", "engelle", "iptal",
        "tamamlandı", "tamam", "bitti", "mesaj gönder", "bugün", "dün",
        "ne yapmak", "emin misin", "henüz arkadaş"
    )

    private val tickRunnable = object : Runnable {
        override fun run() {
            tickScheduled = false
            if (!isRunning) return

            val elapsed = System.currentTimeMillis() - lastClickTimeMs
            if (elapsed < minCooldownMs) {
                scheduleNextTick(minCooldownMs - elapsed)
                return
            }

            val root = getPrimarySnapRoot()
            if (root != null) {
                try {
                    processCurrentScreen(root)
                } catch (e: Exception) {
                    Log.e(TAG, "Islem hatasi", e)
                }
            }

            if (isRunning) {
                val delay = if (mode == Mode.SCROLLING_TO_BOTTOM) {
                    Random.nextLong(650, 950)
                } else {
                    Random.nextLong(950, 1250)
                }
                scheduleNextTick(delay)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (isRunning) resetStateAndStartLoop()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isRunning) return
        if (event?.packageName?.toString() == SNAP_PACKAGE && !tickScheduled) {
            val elapsed = System.currentTimeMillis() - lastClickTimeMs
            val wait = if (elapsed < minCooldownMs) minCooldownMs - elapsed else 900L
            scheduleNextTick(wait)
        }
    }

    private fun resetStateAndStartLoop() {
        lastScrollSignature = ""
        unchangedScrollCount = 0
        lastClickTimeMs = 0L
        minCooldownMs = 900L
        waitingForListReturn = false
        waitForListTicks = 0
        chatOpenTicks = 0
        exitingSheet2A = false
        handler.removeCallbacks(tickRunnable)
        tickScheduled = false
        scheduleNextTick(500)
    }

    private fun stopLoop() {
        waitingForListReturn = false
        waitForListTicks = 0
        chatOpenTicks = 0
        exitingSheet2A = false
        handler.removeCallbacks(tickRunnable)
        tickScheduled = false
    }

    private fun scheduleNextTick(delayMs: Long) {
        if (tickScheduled) return
        tickScheduled = true
        handler.postDelayed(tickRunnable, delayMs)
    }

    private fun markClick(cooldownMs: Long) {
        lastClickTimeMs = System.currentTimeMillis()
        minCooldownMs = cooldownMs
    }

    private fun getPrimarySnapRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null && active.packageName?.toString() == SNAP_PACKAGE) return active
        return windows?.firstOrNull { it.root?.packageName?.toString() == SNAP_PACKAGE }?.root
    }

    private fun getAllSnapRoots(fallback: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        try {
            windows?.forEach { w ->
                val wr = w.root
                if (wr != null && wr.packageName?.toString() == SNAP_PACKAGE) {
                    list.add(wr)
                }
            }
        } catch (_: Exception) {
        }
        if (list.isEmpty()) list.add(fallback)
        return list
    }

    private fun processCurrentScreen(root: AccessibilityNodeInfo) {
        when (mode) {
            Mode.SCROLLING_TO_BOTTOM -> handleScrollToBottom(root)
            Mode.CLEANING_FROM_BOTTOM -> handleCleaning(root)
        }
    }

    private fun handleScrollToBottom(root: AccessibilityNodeInfo) {
        val sig = buildScreenSignature(root)
        if (sig.isNotEmpty() && sig == lastScrollSignature) {
            unchangedScrollCount++
            if (unchangedScrollCount >= 1) {
                mode = Mode.CLEANING_FROM_BOTTOM
                unchangedScrollCount = 0
                waitingForListReturn = false
                chatOpenTicks = 0
                Log.d(TAG, "En alta ulasildi.")
                return
            }
        } else {
            lastScrollSignature = sig
            unchangedScrollCount = 0
        }

        val scrollable = findScrollableNode(root)
        if (scrollable != null) {
            if (!scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                performSwipeDown()
            }
        } else {
            performSwipeDown()
        }
    }

    private fun handleCleaning(root: AccessibilityNodeInfo) {
        val roots = getAllSnapRoots(root)
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()

        val allTexts = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        for (r in roots) collectAllTextNodes(r, allTexts)

        fun hasText(sub: String): Boolean {
            val s = sub.lowercase(trLocale)
            return allTexts.any { (n, _) ->
                val t = n.text?.toString()?.lowercase(trLocale) ?: ""
                val d = n.contentDescription?.toString()?.lowercase(trLocale) ?: ""
                t.contains(s) || d.contains(s)
            }
        }

        fun findExactButton(label: String): Pair<AccessibilityNodeInfo, Rect>? {
            val target = label.lowercase(trLocale)
            val matches = allTexts.filter { (n, r) ->
                val t = n.text?.toString()?.trim()?.lowercase(trLocale) ?: ""
                val d = n.contentDescription?.toString()?.trim()?.lowercase(trLocale) ?: ""
                (t == target || d == target) && r.width() > 0 && r.height() > 0
            }
            if (matches.isEmpty()) return null
            val clickable = matches.filter { isSelfOrParentClickable(it.first) }
            val pool = if (clickable.isNotEmpty()) clickable else matches
            return pool.maxByOrNull { it.second.bottom }
        }

        val isConfirmScreen = hasText("emin misin") || hasText("engellemek istediğinden") || hasText("iptal et")
        val isSheet2A = hasText("ne yapmak istiyorsun") || hasText("sohbeti sil") || hasText("tamamlandı")
        val isSheet2B = hasText("ne yapmak istersin") || hasText("şikayet et") || hasText("bitti")
        val hasReportOrBlock = hasText("bildir veya engelle") || hasText("bildir ve engelle")
        val isListScreen = (hasText("son eklenenler") || hasText("recently added")) &&
            !isConfirmScreen && !isSheet2A && !isSheet2B && !hasReportOrBlock

        // 0. En son onay "Engelle" butonuna basıldıysa temiz listeye dönene kadar bekle
        if (waitingForListReturn) {
            if (isListScreen) {
                waitingForListReturn = false
                waitForListTicks = 0
                chatOpenTicks = 0
                markClick(900L)
                Log.d(TAG, "Son Eklenenler listesine donuldu.")
            } else {
                waitForListTicks++
                if (waitForListTicks >= 7) {
                    waitingForListReturn = false
                    waitForListTicks = 0
                    chatOpenTicks = 0
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    markClick(1000L)
                }
            }
            return
        }

        // 3 secenekli menu (2A) gorulduyse liste ekranina donene kadar geri cik
        if (exitingSheet2A) {
            if (isListScreen) {
                exitingSheet2A = false
                chatOpenTicks = 0
                markClick(800L)
                Log.d(TAG, "2A sonrasi listeye donuldu, kisi yeniden secilecek.")
            } else {
                performGlobalAction(GLOBAL_ACTION_BACK)
                markClick(750L)
            }
            return
        }

        // EKRAN 3: "...engellemek istediğinden emin misin?" -> ortadaki koyu "Engelle" (y ≈ %52.8)
        if (isConfirmScreen) {
            val btn = findExactButton("engelle")
            if (btn != null) {
                tapNodeOrCenter(btn.first, btn.second)
            } else {
                tapPoint(w * 0.50f, h * 0.528f)
            }
            removedCount++
            waitingForListReturn = true
            waitForListTicks = 0
            chatOpenTicks = 0
            markClick(2000L)
            return
        }

        // EKRAN 2A (3 secenekli): Engelle'ye basmadan geri cik ve listeye donup kisiyi yeniden sec
        if (isSheet2A) {
            exitingSheet2A = true
            chatOpenTicks = 0
            performGlobalAction(GLOBAL_ACTION_BACK)
            markClick(750L)
            Log.d(TAG, "3 secenekli ekran (2A) algilandi, listeye donuluyor.")
            return
        }

        // EKRAN 2B: "Ne yapmak istersin?" -> 2. sıra "Engelle" (y ≈ %84.5)
        if (isSheet2B) {
            val btn = findExactButton("engelle")
            if (btn != null) {
                tapNodeOrCenter(btn.first, btn.second)
            } else {
                tapPoint(w * 0.50f, h * 0.845f)
            }
            chatOpenTicks = 0
            markClick(950L)
            return
        }

        // EKRAN 1: Sohbet ekranı -> "Bildir veya Engelle" kırmızı butonu
        if (hasReportOrBlock) {
            val target = allTexts.firstOrNull { (n, _) ->
                val t = n.text?.toString()?.lowercase(trLocale) ?: ""
                val d = n.contentDescription?.toString()?.lowercase(trLocale) ?: ""
                t.contains("bildir veya engelle") || t.contains("bildir ve engelle") ||
                    d.contains("bildir veya engelle") || d.contains("bildir ve engelle")
            }
            if (target != null) {
                tapNodeOrCenter(target.first, target.second)
                chatOpenTicks = 0
                markClick(950L)
                return
            }
        }

        // EKRAN 0: Son Eklenenler listesi -> en alttaki kişiye dokun
        if (isListScreen) {
            chatOpenTicks = 0
            if (tapBottomMostPersonText(allTexts, w, h)) {
                markClick(1000L)
                return
            }
        }

        // Sohbet/ara ekranda takılı kaldıysa geri dön
        chatOpenTicks++
        if (chatOpenTicks >= 4) {
            chatOpenTicks = 0
            performGlobalAction(GLOBAL_ACTION_BACK)
            markClick(1000L)
        }
    }

    private fun tapBottomMostPersonText(
        allTexts: List<Pair<AccessibilityNodeInfo, Rect>>,
        screenW: Float,
        screenH: Float
    ): Boolean {
        val minTop = (screenH * 0.17f).toInt()
        val maxBottom = (screenH * 0.87f).toInt()
        val maxLeft = (screenW * 0.72f).toInt()

        val candidates = allTexts.filter { (n, r) ->
            val t = n.text?.toString()?.trim() ?: ""
            if (t.length < 2) return@filter false
            val low = t.lowercase(trLocale)
            val ignored = ignoredContains.any { low.contains(it) }
            !ignored && r.top >= minTop && r.bottom <= maxBottom && r.left <= maxLeft && r.width() > 20 && r.height() > 15
        }

        val (_, rect) = candidates.maxByOrNull { it.second.bottom } ?: return false
        tapPoint(screenW * 0.40f, rect.exactCenterY())
        return true
    }

    private fun collectAllTextNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<Pair<AccessibilityNodeInfo, Rect>>
    ) {
        if (node == null) return
        val hasText = !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()
        if (hasText) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                out.add(node to r)
            }
        }
        for (i in 0 until node.childCount) {
            collectAllTextNodes(node.getChild(i), out)
        }
    }

    private fun isSelfOrParentClickable(node: AccessibilityNodeInfo?): Boolean {
        var cur = node
        var depth = 0
        while (cur != null && depth < 3) {
            if (cur.isClickable && cur.isEnabled) return true
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun tapNodeOrCenter(@Suppress("UNUSED_PARAMETER") node: AccessibilityNodeInfo, rect: Rect) {
        // Snapchat'in ozel alt menuleri ACTION_CLICK'i sessizce yutabildigi icin
        // her zaman gercek parmak dokunusu (dispatchGesture) kullaniyoruz.
        tapPoint(rect.exactCenterX(), rect.exactCenterY())
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val found = findScrollableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun buildScreenSignature(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        collectTexts(root, sb, 0)
        return sb.toString()
    }

    private fun collectTexts(node: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int) {
        if (node == null || depth > 12 || sb.length > 600) return
        val t = node.text?.toString()?.trim()
        if (!t.isNullOrEmpty()) sb.append(t).append('|')
        for (i in 0 until node.childCount) {
            collectTexts(node.getChild(i), sb, depth + 1)
        }
    }

    private fun tapPoint(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 90))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun performSwipeDown() {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val path = Path().apply {
            moveTo(cx, dm.heightPixels * 0.78f)
            lineTo(cx, dm.heightPixels * 0.25f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        dispatchGesture(gesture, null, null)
    }

    override fun onInterrupt() {
        stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        stop()
        instance = null
    }
}
