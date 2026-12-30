package com.example.snapcleaner

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.random.Random

class SnapchatCleanerService : AccessibilityService() {

    enum class Mode {
        SCROLLING_TO_BOTTOM,
        CLEANING_FROM_BOTTOM
    }

    private val handler = Handler(Looper.getMainLooper())
    private var isProcessing = false
    private var lastScrollSignature = ""
    private var unchangedScrollCount = 0

    companion object {
        @Volatile
        var isRunning = false

        @Volatile
        var removedCount = 0

        @Volatile
        private var mode = Mode.SCROLLING_TO_BOTTOM

        fun start() {
            mode = Mode.SCROLLING_TO_BOTTOM
            removedCount = 0
            isRunning = true
        }

        fun stop() {
            isRunning = false
        }

        fun modeLabel(): String = when (mode) {
            Mode.SCROLLING_TO_BOTTOM -> "En alta iniliyor"
            Mode.CLEANING_FROM_BOTTOM -> "Alttan temizleniyor"
        }
    }

    private val confirmLabels = listOf(
        "Çıkar", "Kaldır", "Evet", "Remove", "Yes", "Cancel Request", "İsteği İptal Et"
    )

    private val removeMenuLabels = listOf(
        "Arkadaşı Çıkar", "Remove Friend", "Arkadaşlıktan Çıkar"
    )

    private val manageLabels = listOf(
        "Arkadaşlığı Yönet", "Manage Friendship"
    )

    private val sentButtonLabels = listOf(
        "Eklendi", "Added", "İstek Gönderildi", "Requested"
    )

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isRunning || isProcessing) return
        if (event?.packageName?.toString() != "com.snapchat.android") return

        isProcessing = true
        val delay = if (mode == Mode.SCROLLING_TO_BOTTOM) {
            Random.nextLong(700, 1100)
        } else {
            Random.nextLong(1300, 2300)
        }

        handler.postDelayed({
            try {
                processCurrentScreen()
            } finally {
                isProcessing = false
            }
        }, delay)
    }

    private fun processCurrentScreen() {
        val root = rootInActiveWindow ?: return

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
                return
            }
        } else {
            lastScrollSignature = currentSignature
            unchangedScrollCount = 0
        }

        val scrollable = findScrollableNode(root)
        if (scrollable != null) {
            val scrolled = scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            if (!scrolled) {
                performSwipe(scrollDown = true)
            }
        } else {
            performSwipe(scrollDown = true)
        }
    }

    private fun handleCleaningFromBottom(root: AccessibilityNodeInfo) {
        // 1. Açık onay penceresi varsa tamamla
        if (findAndClickBottomMost(root, confirmLabels, exactMatch = true, countAsRemoval = true)) return

        // 2. "Arkadaşı Çıkar" menü öğesi görünüyorsa tıkla
        if (findAndClickBottomMost(root, removeMenuLabels, exactMatch = false, countAsRemoval = false)) return

        // 3. "Arkadaşlığı Yönet" görünüyorsa tıkla
        if (findAndClickBottomMost(root, manageLabels, exactMatch = false, countAsRemoval = false)) return

        // 4. Ekrandaki en alttaki (en eski) "Eklendi" butonuna tıkla
        if (findAndClickBottomMost(root, sentButtonLabels, exactMatch = true, countAsRemoval = true)) return

        // 5. Ekranda silinecek buton kalmadıysa yukarı (daha yeniye) kaydır
        val scrollable = findScrollableNode(root)
        if (scrollable != null) {
            val scrolled = scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            if (!scrolled) {
                performSwipe(scrollDown = false)
            }
        } else {
            performSwipe(scrollDown = false)
        }
    }

    private fun findAndClickBottomMost(
        root: AccessibilityNodeInfo,
        labels: List<String>,
        exactMatch: Boolean,
        countAsRemoval: Boolean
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

        // En büyük bottom değeri ekranın en altındaki (en eski) öğeyi temsil eder
        val sorted = candidates.sortedByDescending { it.second }
        for ((node, _) in sorted) {
            if (clickNodeOrParent(node)) {
                if (countAsRemoval) removedCount++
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
        val displayMetrics = resources.displayMetrics
        val centerX = displayMetrics.widthPixels / 2f
        val startY = if (scrollDown) displayMetrics.heightPixels * 0.78f else displayMetrics.heightPixels * 0.25f
        val endY = if (scrollDown) displayMetrics.heightPixels * 0.25f else displayMetrics.heightPixels * 0.78f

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
        handler.removeCallbacksAndMessages(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        stop()
        handler.removeCallbacksAndMessages(null)
    }
}
