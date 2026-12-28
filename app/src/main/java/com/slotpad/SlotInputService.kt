package com.slotpad

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * ゲームパッドのボタン入力を画面タップに変換する AccessibilityService。
 *
 * onKeyEvent() はフォアグラウンドアプリより先に呼ばれるため、
 * 対象アプリが前面にある状態でもボタンを横取りできる。
 */
class SlotInputService : AccessibilityService() {

    companion object {
        private const val TAG = "SlotInputService"

        /** サービスが動いているか外部から確認するためのフラグ */
        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * 設定画面が前面にある間だけ MainActivity が設定する。
         *
         * これが設定されている間はタップを合成せず、ボタンとレバーの入力を
         * ここへ渡す（入力モニタとキー学習に使う）。設定画面の上を誤って
         * タップしないため。キーも消費して画面には流さない。ダイアログ表示中に
         * 流すと、ダイアログのボタンのクリックとして解釈されてしまうため。
         */
        @Volatile
        var settingsMonitor: SettingsMonitor? = null

        private val settingsInFront: Boolean get() = settingsMonitor != null

        /** 設定画面が前面でも、そのまま流すシステムキー */
        private val PASS_THROUGH_KEYS = setOf(
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_POWER,
        )
    }

    interface SettingsMonitor {
        /** 押されたキー。十字キーはここには来ず onLever に来る */
        fun onKey(keyCode: Int, device: android.view.InputDevice?)
        fun onLever(tilted: Boolean)
    }

    private lateinit var store: MappingStore

    /** 押しっぱなし中のストロークと、押した位置（HOLD モード用） */
    private class ActiveHold(
        val stroke: GestureDescription.StrokeDescription,
        val x: Float,
        val y: Float,
    )

    private val activeHolds = HashMap<Int, ActiveHold>()

    private val lever = LeverDetector()

    /**
     * 送る順番を待っているジェスチャー。
     *
     * dispatchGesture() は、進行中のジェスチャーがあるとそれを途中で打ち切る。
     * スライド打ちのように前のタップ（既定 40ms）が終わる前に次のボタンを押すと、
     * 前のタップが取り消され、アプリによっては後のタップも受け付けなくなる。
     * そのため 1 つずつ送り、前のものが終わってから次を送る。
     *
     * さらに、指を離してから次に下ろすまで、プロファイルの minGapMs だけ空ける。タッチを
     * 1 フレームごとに読むアプリは、1 フレームより短い隙間を読み落とす。
     * 指を下ろしている時間の下限はジェスチャー自身の長さで守る（onPress）。
     */
    private class Pending(
        val gesture: GestureDescription,
        /** 指を下ろすジェスチャーか（タップと長押しの開始） */
        val startsTouch: Boolean,
        /** 終わったら指が上がっているか（タップと長押しの終了） */
        val endsTouch: Boolean,
    )

    private val pendingGestures = ArrayDeque<Pending>()
    private var inFlight: Pending? = null
    private val gestureInFlight: Boolean get() = inFlight != null

    /** 最後に指が上がった時刻（uptimeMillis） */
    private var lastUpAt = 0L

    /** 最後に長押しの開始を送り出した時刻（uptimeMillis） */
    private var lastHoldStartAt = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val sendNext = Runnable { sendNextGesture() }

    private val gestureCallback = object : GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) = onGestureFinished()
        override fun onCancelled(gestureDescription: GestureDescription?) = onGestureFinished()
    }

    /** 押されている十字キー。斜め入力で 2 つ重なっても 1 回の押下として扱う */
    private val heldDpadKeys = HashSet<Int>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = MappingStore(this)
        // レバーの軸入力（MotionEvent）を受け取るのは Android 14 以降だけ。
        // 受け取ったジョイスティックのイベントは対象アプリには届かなくなる。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            serviceInfo = serviceInfo.apply {
                motionEventSources = android.view.InputDevice.SOURCE_JOYSTICK
            }
        }
        isRunning = true
        Log.i(TAG, "service connected")
    }

    override fun onDestroy() {
        isRunning = false
        clearPendingGestures()
        activeHolds.clear()
        heldDpadKeys.clear()
        lever.reset()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 画面の状態監視は不要
    }

    override fun onInterrupt() {
        clearPendingGestures()
        activeHolds.clear()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = normalizeKeyCode(event.keyCode)

        // 十字キーの押下状態は設定画面が前面でも追い続ける。
        // 離した分を取りこぼすと、以後ずっと倒れたままの扱いになるため。
        // 設定画面へは settingsMonitor 経由で渡すので、ここでは流さない
        if (keyCode == LEVER_KEYCODE) {
            onDpadLever(event)
            return settingsInFront || store.find(LEVER_KEYCODE) != null
        }

        // 長押し中のキーは、設定画面に切り替わった後でも登録が消えた後でも、離したら必ず指を離す
        if (event.action == KeyEvent.ACTION_UP) releaseHold(keyCode)

        settingsMonitor?.let { monitor ->
            // コントローラ以外（ソフトキーボードや物理キーボード）は文字入力に使うので流す。
            // キーボードとして認識されたコントローラも、設定画面側の dispatchKeyEvent で拾える
            if (event.keyCode in PASS_THROUGH_KEYS || !isFromController(event)) return false
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                monitor.onKey(keyCode, event.device)
            }
            return true
        }

        val mapping = store.find(keyCode) ?: return false

        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) onPress(mapping)
        // 対象アプリにキーを渡さない
        return true
    }

    private fun isFromController(event: KeyEvent): Boolean =
        event.isFromSource(android.view.InputDevice.SOURCE_GAMEPAD) ||
            event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK)

    /** レバーがジョイスティック軸で届く場合（Android 14 以降） */
    override fun onMotionEvent(event: MotionEvent) {
        if (lever.update(event)) onLever(lever.tilted)
    }

    /** レバーが十字キーで届く場合。どれか 1 つでも押されていれば倒れている */
    private fun onDpadLever(event: KeyEvent) {
        val wasTilted = heldDpadKeys.isNotEmpty()
        when (event.action) {
            KeyEvent.ACTION_DOWN -> heldDpadKeys.add(event.keyCode)
            KeyEvent.ACTION_UP -> heldDpadKeys.remove(event.keyCode)
        }
        val tilted = heldDpadKeys.isNotEmpty()
        if (tilted != wasTilted) onLever(tilted)
    }

    /** レバーは方向を問わず、倒したら押下・中立に戻したら離した扱いにする */
    private fun onLever(tilted: Boolean) {
        settingsMonitor?.onLever(tilted)

        if (!tilted) {
            releaseHold(LEVER_KEYCODE)
            return
        }
        if (settingsInFront) return

        val mapping = store.find(LEVER_KEYCODE) ?: return
        onPress(mapping)
    }

    private fun onPress(mapping: ResolvedMapping) {
        val (x, y) = toPixels(mapping.normX, mapping.normY)
        val minTouchMs = store.timing().first
        val path = Path().apply { moveTo(x, y) }

        // 長押し中に別のボタンを押したら、先に長押しの指を離す。
        // 離さずに次を送ると dispatchGesture() が長押しを打ち切り、アプリには
        // 指を離したのではなく取り消しとして届く。全ボタンを HOLD にして
        // スライド打ちすると、左と中が取り消しになり反応しなかった
        activeHolds.keys.toList().forEach { releaseHold(it) }

        if (mapping.def.hold) {
            // 押している間タッチを継続する。
            // willContinue = true のストロークは、送り終わった後も指が下りたまま残る。
            // 物理ボタンを離したら continueStroke(willContinue = false) で指を上げる。
            //
            // 以前は 60ms ごとに continueStroke で繋ぎ直していたが、実際には
            // 繋ぎ直しは毎回拒否されていた（エミュレータの Android 15 で確認）。
            // 拒否のたびに進行中の別のタップまで打ち切られるため、やめた。
            //
            // 指は 1px だけ minTouchMs かけて動かす。1 点に置くだけだと途中の
            // 動きが省かれ、指を下ろした瞬間に完了扱いになる。ただ動かしても
            // 完了の知らせは終わりより早く届くので、離す続きを送る時刻は
            // sendNextGesture() で別に守る
            path.lineTo(x + 1f, y)
            val stroke = GestureDescription.StrokeDescription(
                path, 0L, minTouchMs, /* willContinue = */ true
            )
            activeHolds[mapping.def.keyCode] = ActiveHold(stroke, x + 1f, y)
            dispatch(stroke, startsTouch = true, endsTouch = false)
        } else {
            val stroke = GestureDescription.StrokeDescription(
                path, 0L, maxOf(mapping.def.tapDurationMs, minTouchMs)
            )
            dispatch(stroke, startsTouch = true, endsTouch = true)
        }
    }

    /**
     * 長押し中なら指を離す。長押ししていなければ何もしない。
     *
     * 長押し中に別のボタンを押したときは onPress() が先にここを呼ぶので、
     * そのあと物理ボタンを離しても、もう長押しは残っておらず何もしない。
     */
    private fun releaseHold(keyCode: Int) {
        val hold = activeHolds.remove(keyCode) ?: return
        val path = Path().apply { moveTo(hold.x, hold.y) }
        // willContinue = false で指を離す
        dispatch(hold.stroke.continueStroke(path, 0L, 1L, false), startsTouch = false, endsTouch = true)
    }

    private fun dispatch(
        stroke: GestureDescription.StrokeDescription,
        startsTouch: Boolean,
        endsTouch: Boolean,
    ) {
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        pendingGestures.addLast(Pending(gesture, startsTouch, endsTouch))
        if (!gestureInFlight) sendNextGesture()
    }

    private fun sendNextGesture() {
        handler.removeCallbacks(sendNext)
        while (!gestureInFlight) {
            val next = pendingGestures.firstOrNull() ?: return
            // 指を下ろすものは、前に離してから minGapMs 待つ。
            // 長押しを離す続きは、長押しの開始が完了したうえで、
            // 送り出してから minTouchMs + RELEASE_MARGIN_MS 経ってから送る
            val now = SystemClock.uptimeMillis()
            val (minTouchMs, minGapMs) = store.timing()
            val earliest = if (next.startsTouch) {
                lastUpAt + minGapMs
            } else {
                lastHoldStartAt + minTouchMs + RELEASE_MARGIN_MS
            }
            if (now < earliest) {
                handler.postDelayed(sendNext, earliest - now)
                return
            }
            pendingGestures.removeFirst()
            if (dispatchGesture(next.gesture, gestureCallback, handler)) {
                inFlight = next
                if (next.startsTouch && !next.endsTouch) lastHoldStartAt = now
            } else {
                Log.w(TAG, "dispatchGesture rejected")
            }
        }
    }

    private fun onGestureFinished() {
        if (inFlight?.endsTouch == true) lastUpAt = SystemClock.uptimeMillis()
        inFlight = null
        sendNextGesture()
    }

    private fun clearPendingGestures() {
        handler.removeCallbacks(sendNext)
        pendingGestures.clear()
        inFlight = null
    }

    /** 正規化座標 (0.0〜1.0) を実ピクセルへ変換する */
    private fun toPixels(nx: Float, ny: Float): Pair<Float, Float> {
        val size = screenSize()
        return Pair(nx * size.x, ny * size.y)
    }

    private fun screenSize(): Point {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            @Suppress("DEPRECATION")
            val display: Display = wm.defaultDisplay
            Point().also { @Suppress("DEPRECATION") display.getRealSize(it) }
        }
    }
}

/**
 * 長押しを離すまでの待ちに足す時間。送り出してから実際に指が下りるまで
 * 最大 15ms ほどかかることがあるため（エミュレータの Android 15 で測定）
 */
private const val RELEASE_MARGIN_MS = 20L
