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

    private val handler = Handler(Looper.getMainLooper())
    private var tickScheduled = false
    private var lastScrollSignature = ""
    private var unchangedScrollCount = 0
    private var openedProfile = false
    private var profileStepAttempts = 0
    private var lastClickTimeMs = 0L
    private var minCooldownMs = 1000L
    private var blockClicksForCurrentPerson = 0
    private var waitingForListReturn = false
    private var waitForListTicks = 0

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

    private val exactBlockLabels = listOf(
        "Engelle", "Block"
    )

    private val reportOrBlockLabels = listOf(
        "Bildir veya Engelle", "Bildir ve Engelle", "Report or Block", "Report and Block"
    )

    private val confirmLabels = listOf(
        "Çıkar", "Kaldır", "Evet", "Remove", "Yes", "İsteği İptal Et", "Cancel Request"
    )

    private val moreMenuDescriptions = listOf(
        "Diğer", "Daha fazla", "Seçenekler", "Menü", "More", "Options", "Menu"
    )

    private val ignoredListTexts = listOf(
        "Son Eklenenler", "Recently Added", "Arkadaş Ekle", "Add Friends",
        "Hızlı Ekle", "Quick Add", "Ara", "Search", "Sohbet", "Chat",
        "Hikayeler", "Stories", "Spotlight", "Harita", "Map",
        "Tümünü Gör", "View All", "Abonelikler", "Subscriptions",
        "Eklenenler", "Beni Ekleyenler", "Added Me", "Yoksay", "Ignore",
        "Kabul Et", "Accept", "Şikayet et", "Report",
        "Bildir", "Sohbeti sil", "Delete Chat", "Clear Chat", "Engelle", "Block"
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

            val root = rootInActiveWindow ?: windows?.firstOrNull { it.root?.packageName?.toString() == SNAP_PACKAGE }?.root
            if (root != null && root.packageName?.toString() == SNAP_PACKAGE) {
                try {
                    processCurrentScreen(root)
                } catch (e: Exception) {
                    Log.e(TAG, "Islem hatasi", e)
                }
            }

            if (isRunning) {
                val nextDelay = when {
                    mode == Mode.SCROLLING_TO_BOTTOM -> Random.nextLong(650, 1000)
                    openedProfile -> Random.nextLong(1050, 1300)
                    else -> Random.nextLong(1050, 1350)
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
            val elapsed = System.currentTimeMillis() - lastClickTimeMs
            val wait = if (elapsed < minCooldownMs) minCooldownMs - elapsed else 1000L
            scheduleNextTick(wait)
        }
    }

    private fun resetStateAndStartLoop() {
        lastScrollSignature = ""
        unchangedScrollCount = 0
        openedProfile = false
        profileStepAttempts = 0
        lastClickTimeMs = 0L
        minCooldownMs = 1000L
        blockClicksForCurrentPerson = 0
        waitingForListReturn = false
        waitForListTicks = 0
        handler.removeCallbacks(tickRunnable)
        tickScheduled = false
        scheduleNextTick(500)
    }

    private fun stopLoop() {
        openedProfile = false
        profileStepAttempts = 0
        blockClicksForCurrentPerson = 0
        waitingForListReturn = false
        waitForListTicks = 0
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
            if (unchangedScrollCount >= 1) {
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
        val allRoots = getAllWindowRoots(root)
        val popupOpen = allRoots.any { isPopupMenuOpen(it) }
        val exactBlockVisible = hasExactBlockButton(root)
        val backOnCleanList = allRoots.any { isOnRecentlyAddedList(it) } && !popupOpen && !exactBlockVisible

        // 0. En son onay "Engelle" butonuna basıldıysa LİSTE EKRANINA dönene kadar HİÇBİR şeye basma
        if (waitingForListReturn) {
            if (backOnCleanList) {
                waitingForListReturn = false
                openedProfile = false
                profileStepAttempts = 0
                blockClicksForCurrentPerson = 0
                waitForListTicks = 0
                markClick(900L)
                Log.d(TAG, "Liste ekranina donuldu, sonraki kisiye geciliyor.")
            } else {
                waitForListTicks++
                Log.d(TAG, "Liste ekranina donulmesi bekleniyor ($waitForListTicks)...")
                if (waitForListTicks >= 7) {
                    // Uzun süre listeye dönmezse kilitlenmeyi önle
                    waitingForListReturn = false
                    openedProfile = false
                    blockClicksForCurrentPerson = 0
                    waitForListTicks = 0
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    markClick(1000L)
                }
            }
            return
        }

        // Eğer tek "Engelle" tıklamasıyla doğrudan listeye dönüldüyse sayacı sıfırla
        if (blockClicksForCurrentPerson > 0 && backOnCleanList) {
            blockClicksForCurrentPerson = 0
            openedProfile = false
            profileStepAttempts = 0
        }

        // 1. Öncelik: Menüde (#1) veya onay penceresinde (#2) tam "Engelle" / "Block"
        // Aynı kişi için EN FAZLA 2 kez (menü + onay) tıklanabilir; ardından liste dönene kadar kilitlenir.
        if (blockClicksForCurrentPerson < 2 && findAndTapExactBlock(root)) {
            val isConfirmPopup = !allRoots.any { hasMenuWordsWithoutCancel(it) }
            blockClicksForCurrentPerson++
            openedProfile = true
            profileStepAttempts = 0
            if (blockClicksForCurrentPerson >= 2 || isConfirmPopup) {
                removedCount++
                waitingForListReturn = true
                waitForListTicks = 0
                Log.d(TAG, "Onay Engelle tiklandi; liste ekranina donulmesi bekleniyor.")
                markClick(1200L)
            } else {
                markClick(1000L)
            }
            return
        }

        // 2. Öncelik: "Bildir veya Engelle" / "Bildir ve Engelle" butonu
        if (blockClicksForCurrentPerson == 0 && allRoots.any { findAndClickBottomMost(it, reportOrBlockLabels, exactMatch = false) }) {
            openedProfile = true
            profileStepAttempts = 0
            markClick(1000L)
            return
        }

        // 3. Eğer menü (Sohbeti sil / Bildir / Şikayet et / İptal) açıksa ASLA alttaki satıra dokunma
        if (popupOpen) {
            Log.d(TAG, "Secenek menusu acik, sadece Engelle bekleniyor.")
            return
        }

        // 4. Diğer onay butonları
        if (allRoots.any { findAndClickBottomMost(it, confirmLabels, exactMatch = true) }) {
            removedCount++
            waitingForListReturn = true
            waitForListTicks = 0
            blockClicksForCurrentPerson = 0
            openedProfile = false
            profileStepAttempts = 0
            markClick(1200L)
            return
        }

        // Liste ekranına döndüysek sıradaki kişiyi seçmeye hazırız
        if (openedProfile && backOnCleanList) {
            openedProfile = false
            profileStepAttempts = 0
            blockClicksForCurrentPerson = 0
            Log.d(TAG, "Son Eklenenler listesine donuldu, siradaki kisi seciliyor.")
        }

        if (openedProfile) {
            profileStepAttempts++
            if (profileStepAttempts >= 3) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                openedProfile = false
                profileStepAttempts = 0
                blockClicksForCurrentPerson = 0
                markClick(1000L)
                return
            }
            return
        }

        if (tapBottomMostPersonText(root)) {
            openedProfile = true
            profileStepAttempts = 0
            blockClicksForCurrentPerson = 0
            waitingForListReturn = false
            markClick(1000L)
            return
        }

        Log.d(TAG, "Listede hedef kisi metni bulunamadi, bekleniyor.")
    }

    private fun hasExactBlockButton(root: AccessibilityNodeInfo): Boolean {
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        for (wr in getAllWindowRoots(root)) {
            collectExactBlockNodes(wr, candidates)
        }
        return candidates.isNotEmpty()
    }

    private fun getAllWindowRoots(activeRoot: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            val winList = windows
            if (!winList.isNullOrEmpty()) {
                for (w in winList) {
                    val wr = w.root ?: continue
                    if (wr.packageName?.toString() == SNAP_PACKAGE) {
                        roots.add(wr)
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (roots.isEmpty()) {
            roots.add(activeRoot)
        }
        return roots
    }

    private fun findAndTapExactBlock(root: AccessibilityNodeInfo): Boolean {
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        for (wr in getAllWindowRoots(root)) {
            collectExactBlockNodes(wr, candidates)
        }
        if (candidates.isEmpty()) return false

        // Önce gerçekten tıklanabilir olan en alttaki "Engelle" butonunu tercih et (başlık metnini atla)
        val clickableOnly = candidates.filter { isSelfOrParentClickable(it.first) }
        val pool = if (clickableOnly.isNotEmpty()) clickableOnly else candidates
        val (targetNode, r) = pool.maxByOrNull { it.second.bottom } ?: return false

        if (!clickOrTapNode(targetNode)) {
            tapPoint(r.exactCenterX(), r.exactCenterY())
        }
        return true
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

    private fun collectExactBlockNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<Pair<AccessibilityNodeInfo, Rect>>
    ) {
        if (node == null) return
        val rawText = node.text?.toString()?.trim()?.lowercase(Locale("tr", "TR")) ?: ""
        val rawDesc = node.contentDescription?.toString()?.trim()?.lowercase(Locale("tr", "TR")) ?: ""

        val forbidden = listOf("bildir", "sohbet", "şikayet", "sikayet", "iptal", "report", "delete", "clear", "cancel", "veya", "engelini", "engellen", "istiyor")
        val allowed = listOf("engelle", "engelle?", "evet, engelle", "block", "block?", "yes, block")
        val textOk = allowed.contains(rawText) && forbidden.none { rawText.contains(it) }
        val descOk = allowed.contains(rawDesc) && forbidden.none { rawDesc.contains(it) }

        if (textOk || descOk) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                out.add(node to r)
            }
        }
        for (i in 0 until node.childCount) {
            collectExactBlockNodes(node.getChild(i), out)
        }
    }

    private fun isPopupMenuOpen(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val t = node.text?.toString()?.lowercase(Locale("tr", "TR")) ?: ""
        val d = node.contentDescription?.toString()?.lowercase(Locale("tr", "TR")) ?: ""
        val menuKeywords = listOf("sohbeti sil", "sohbeti temizle", "şikayet et", "delete chat", "clear chat", "iptal et")
        if (menuKeywords.any { t.contains(it) || d.contains(it) }) {
            return true
        }
        for (i in 0 until node.childCount) {
            if (isPopupMenuOpen(node.getChild(i))) return true
        }
        return false
    }

    private fun hasMenuWordsWithoutCancel(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val t = node.text?.toString()?.lowercase(Locale("tr", "TR")) ?: ""
        val d = node.contentDescription?.toString()?.lowercase(Locale("tr", "TR")) ?: ""
        val words = listOf("sohbeti sil", "sohbeti temizle", "şikayet et", "delete chat", "clear chat")
        if (words.any { t.contains(it) || d.contains(it) }) return true
        for (i in 0 until node.childCount) {
            if (hasMenuWordsWithoutCancel(node.getChild(i))) return true
        }
        return false
    }

    private fun isOnRecentlyAddedList(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val t = node.text?.toString()?.trim()?.lowercase(Locale("tr", "TR")) ?: ""
        val d = node.contentDescription?.toString()?.trim()?.lowercase(Locale("tr", "TR")) ?: ""
        if (t.contains("son eklenenler") || t.contains("recently added") ||
            d.contains("son eklenenler") || d.contains("recently added")) {
            return true
        }
        for (i in 0 until node.childCount) {
            if (isOnRecentlyAddedList(node.getChild(i))) return true
        }
        return false
    }

    private fun tapBottomMostPersonText(root: AccessibilityNodeInfo): Boolean {
        val dm = resources.displayMetrics
        val minTop = (dm.heightPixels * 0.17f).toInt()
        val maxBottom = (dm.heightPixels * 0.87f).toInt()
        val maxLeft = (dm.widthPixels * 0.72f).toInt()

        val candidates = mutableListOf<Pair<String, Rect>>()
        collectVisibleTextNodes(root, minTop, maxBottom, maxLeft, candidates)

        if (candidates.isEmpty()) return false

        val (_, targetRect) = candidates.maxByOrNull { it.second.bottom } ?: return false
        val tapX = dm.widthPixels * 0.40f
        val tapY = targetRect.exactCenterY()
        tapPoint(tapX, tapY)
        return true
    }

    private fun collectVisibleTextNodes(
        node: AccessibilityNodeInfo?,
        minTop: Int,
        maxBottom: Int,
        maxLeft: Int,
        out: MutableList<Pair<String, Rect>>
    ) {
        if (node == null) return
        val text = node.text?.toString()?.trim()
        if (!text.isNullOrEmpty() && text.length >= 2) {
            val lower = text.lowercase(Locale("tr", "TR"))
            val forbiddenContains = listOf("sohbeti sil", "bildir", "şikayet", "sikayet", "engelle", "iptal", "delete chat", "clear chat", "cancel")
            val isIgnored = ignoredListTexts.any { text.equals(it, ignoreCase = true) } || forbiddenContains.any { lower.contains(it) }
            if (!isIgnored) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.top >= minTop && r.bottom <= maxBottom && r.left <= maxLeft && r.width() > 20 && r.height() > 15) {
                    out.add(text to r)
                }
            }
        }
        for (i in 0 until node.childCount) {
            collectVisibleTextNodes(node.getChild(i), minTop, maxBottom, maxLeft, out)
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
                return clickOrTapNode(node)
            }
        }

        val best = candidates.maxByOrNull { n ->
            val r = Rect()
            n.getBoundsInScreen(r)
            r.right
        }
        return best != null && clickOrTapNode(best)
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

        val sorted = candidates.sortedByDescending { it.second }
        for ((node, _) in sorted) {
            if (clickOrTapNode(node)) {
                return true
            }
        }
        return false
    }

    private fun clickOrTapNode(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false

        var current = node
        var depth = 0
        while (current != null && depth < 4) {
            if (current.isClickable && current.isEnabled) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            current = current.parent
            depth++
        }

        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.width() > 0 && r.height() > 0) {
            tapPoint(r.exactCenterX(), r.exactCenterY())
            return true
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

    private fun tapPoint(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 90))
            .build()
        dispatchGesture(gesture, null, null)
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
