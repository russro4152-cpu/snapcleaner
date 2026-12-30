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
import kotlin.random.Random

class SnapchatCleanerService : AccessibilityService() {

    enum class Mode {
        SCROLLING_TO_BOTTOM,
        CLEANING_FROM_BOTTOM
    }

    private val handler = Handler(Looper.getMainLooper())
    private var tickScheduled = false
    private var lastScrollSignature = ""
    private var unchangedScrollCount = 0
    private var openedProfile = false
    private var profileStepAttempts = 0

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

    // Açılan menüde alttaki "Engelle" seçeneği ve onay butonları (TAM eşleşme - "Şikayet et"e dokunmaz)
    private val exactBlockLabels = listOf(
        "Engelle", "Block"
    )

    // İlk çıkan "Bildir veya Engelle" butonu
    private val reportOrBlockLabels = listOf(
        "Bildir veya Engelle", "Report or Block"
    )

    // Diğer olası onay/kaldırma butonları
    private val confirmLabels = listOf(
        "Çıkar", "Kaldır", "Evet", "Remove", "Yes", "İsteği İptal Et", "Cancel Request"
    )

    private val moreMenuDescriptions = listOf(
        "Diğer", "Daha fazla", "Seçenekler", "Menü", "More", "Options", "Menu"
    )

    private val tickRunnable = object : Runnable {
        override fun run() {
            tickScheduled = false
            if (!isRunning) return

            val root = rootInActiveWindow
            if (root != null && root.packageName?.toString() == SNAP_PACKAGE) {
                try {
                    processCurrentScreen(root)
                } catch (e: Exception) {
                    Log.e(TAG, "Islem hatasi", e)
                }
            }

            if (isRunning) {
                val nextDelay = when {
                    mode == Mode.SCROLLING_TO_BOTTOM -> Random.nextLong(700, 1100)
                    openedProfile -> Random.nextLong(900, 1350)
                    else -> Random.nextLong(1200, 1900)
                }
                scheduleNextTick(nextDelay)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (isRunning) {
            resetStateAndStartLoop()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isRunning) return
        if (event?.packageName?.toString() == SNAP_PACKAGE && !tickScheduled) {
            scheduleNextTick(450)
        }
    }

    private fun resetStateAndStartLoop() {
        lastScrollSignature = ""
        unchangedScrollCount = 0
        openedProfile = false
        profileStepAttempts = 0
        handler.removeCallbacks(tickRunnable)
        tickScheduled = false
        scheduleNextTick(500)
    }

    private fun stopLoop() {
        openedProfile = false
        profileStepAttempts = 0
        handler.removeCallbacks(tickRunnable)
        tickScheduled = false
    }

    private fun scheduleNextTick(delayMs: Long) {
        if (tickScheduled) return
        tickScheduled = true
        handler.postDelayed(tickRunnable, delayMs)
    }

    private fun processCurrentScreen(root: AccessibilityNodeInfo) {
        when (mode) {
            Mode.SCROLLING_TO_BOTTOM -> handleScrollToBottom(root)
            Mode.CLEANING_FROM_BOTTOM -> handleCleaningFromBottom(root)
        }
    }

    private fun handleScrollToBottom(root: AccessibilityNodeInfo) {
        val currentSignature = buildScreenSignature(root)
        if (currentSignature == lastScrollSignature && currentSignature.isNotEmpty()) {
            unchangedScrollCount++
            if (unchangedScrollCount >= 3) {
                mode = Mode.CLEANING_FROM_BOTTOM
                unchangedScrollCount = 0
                openedProfile = false
                profileStepAttempts = 0
                Log.d(TAG, "En alta ulasildi, engelleme basliyor.")
                return
            }
        } else {
            lastScrollSignature = currentSignature
            unchangedScrollCount = 0
        }

        val scrollable = findScrollableNode(root)
        if (scrollable != null) {
            val scrolled = scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            if (!scrolled) performSwipe(scrollDown = true)
        } else {
            performSwipe(scrollDown = true)
        }
    }

    private fun handleCleaningFromBottom(root: AccessibilityNodeInfo) {
        // 1. Öncelik: Açılan "Şikayet et / Engelle" menüsündeki veya onay penceresindeki "Engelle" (alttaki)
        if (findAndClickBottomMost(root, exactBlockLabels, exactMatch = true)) {
            removedCount++
            openedProfile = false
            profileStepAttempts = 0
            return
        }

        // 2. Öncelik: "Bildir veya Engelle" butonu
        if (findAndClickBottomMost(root, reportOrBlockLabels, exactMatch = false)) {
            openedProfile = true
            profileStepAttempts = 0
            return
        }

        // 3. Öncelik: Ekstra onay penceresi ("Evet", "Kaldır", "Çıkar" vb.)
        if (findAndClickBottomMost(root, confirmLabels, exactMatch = true)) {
            removedCount++
            openedProfile = false
            profileStepAttempts = 0
            return
        }

        // 4. Kişi profili/penceresi açıldıysa "Bildir veya Engelle"nin yüklenmesini bekle, gerekirse 3 nokta dene
        if (openedProfile) {
            profileStepAttempts++
            if (profileStepAttempts == 2) {
                clickTopRightMoreButton(root)
                return
            }
            if (profileStepAttempts >= 4) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                openedProfile = false
                profileStepAttempts = 0
                return
            }
            return
        }

        // 5. Listede en alttaki kişiye tıkla
        if (clickBottomMostPersonRow(root)) {
            openedProfile = true
            profileStepAttempts = 0
            return
        }

        // 6. Ekranda satır kalmadıysa yukarı (daha yeniye) kaydır
        val scrollable = findScrollableNode(root)
        if (scrollable != null) {
            val scrolled = scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            if (!scrolled) performSwipe(scrollDown = false)
        } else {
            performSwipe(scrollDown = false)
        }
    }

    private fun clickTopRightMoreButton(root: AccessibilityNodeInfo): Boolean {
        val dm = resources.displayMetrics
        val minX = (dm.widthPixels * 0.72f).toInt()
        val maxY = (dm.heightPixels * 0.20f).toInt()

        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectTopRightClickable(root, minX, maxY, candidates)

        for (node in candidates) {
            val desc = node.contentDescription?.toString()?.trim() ?: ""
            if (moreMenuDescriptions.any { desc.contains(it, ignoreCase = true) }) {
                if (clickNodeOrParent(node)) return true
            }
        }

        val best = candidates.maxByOrNull { n ->
            val r = Rect()
            n.getBoundsInScreen(r)
            r.right
        }
        return best != null && clickNodeOrParent(best)
    }

    private fun collectTopRightClickable(
        node: AccessibilityNodeInfo?,
        minX: Int,
        maxY: Int,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null) return
        val r = Rect()
        node.getBoundsInScreen(r)
        if (node.isClickable && node.isEnabled && r.left >= minX && r.bottom <= maxY && r.width() > 0 && r.height() > 0) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectTopRightClickable(node.getChild(i), minX, maxY, out)
        }
    }

    private fun clickBottomMostPersonRow(root: AccessibilityNodeInfo): Boolean {
        val dm = resources.displayMetrics
        val minTop = (dm.heightPixels * 0.16f).toInt()
        val maxBottom = (dm.heightPixels * 0.90f).toInt()
        val minWidth = (dm.widthPixels * 0.55f).toInt()
        val minRowHeight = (dm.density * 48f).toInt()
        val maxRowHeight = (dm.density * 140f).toInt()

        val scrollable = findScrollableNode(root) ?: root
        val rows = mutableListOf<Pair<AccessibilityNodeInfo, Int>>()
        collectPersonRows(scrollable, minTop, maxBottom, minWidth, minRowHeight, maxRowHeight, rows)

        val sorted = rows.sortedByDescending { it.second }
        for ((row, _) in sorted) {
            if (clickNodeOrParent(row)) {
                return true
            }
        }
        return false
    }

    private fun collectPersonRows(
        node: AccessibilityNodeInfo?,
        minTop: Int,
        maxBottom: Int,
        minWidth: Int,
        minRowHeight: Int,
        maxRowHeight: Int,
        out: MutableList<Pair<AccessibilityNodeInfo, Int>>
    ) {
        if (node == null) return
        val r = Rect()
        node.getBoundsInScreen(r)

        if (node.isClickable && node.isEnabled &&
            !node.isScrollable &&
            r.top >= minTop &&
            r.bottom <= maxBottom &&
            r.width() >= minWidth &&
            r.height() in minRowHeight..maxRowHeight
        ) {
            out.add(node to r.bottom)
            return
        }

        for (i in 0 until node.childCount) {
            collectPersonRows(node.getChild(i), minTop, maxBottom, minWidth, minRowHeight, maxRowHeight, out)
        }
    }

    private fun findAndClickBottomMost(
        root: AccessibilityNodeInfo,
        labels: List<String>,
        exactMatch: Boolean
    ): Boolean {
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Int>>()
        val bounds = Rect()

        for (label in labels) {
            val nodes = root.findAccessibilityNodeInfosByText(label) ?: continue
            for (node in nodes) {
                val text = node.text?.toString()?.trim() ?: ""
                val desc = node.contentDescription?.toString()?.trim() ?: ""

                val matched = if (exactMatch) {
                    text.equals(label, ignoreCase = true) || desc.equals(label, ignoreCase = true)
                } else {
                    text.contains(label, ignoreCase = true) || desc.contains(label, ignoreCase = true)
                }

                if (matched) {
                    node.getBoundsInScreen(bounds)
                    candidates.add(node to bounds.bottom)
                }
            }
        }

        // En büyük bottom değeri = ekranın en altındaki seçenek ("Engelle")
        val sorted = candidates.sortedByDescending { it.second }
        for ((node, _) in sorted) {
            if (clickNodeOrParent(node)) {
                return true
            }
        }
        return false
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var current = node
        var depth = 0
        while (current != null && depth < 4) {
            if (current.isClickable && current.isEnabled) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
            depth++
        }
        return false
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
        val text = node.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) {
            sb.append(text).append('|')
        }
        for (i in 0 until node.childCount) {
            collectTexts(node.getChild(i), sb, depth + 1)
        }
    }

    private fun performSwipe(scrollDown: Boolean) {
        val dm = resources.displayMetrics
        val centerX = dm.widthPixels / 2f
        val startY = if (scrollDown) dm.heightPixels * 0.78f else dm.heightPixels * 0.25f
        val endY = if (scrollDown) dm.heightPixels * 0.25f else dm.heightPixels * 0.78f

        val path = Path().apply {
            moveTo(centerX, startY)
            lineTo(centerX, endY)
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
