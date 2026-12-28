package com.slotpad

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast

/**
 * 対象アプリの上に半透明のマーカーを重ね、指でドラッグして
 * ボタンを押したい位置に合わせてから確定するためのオーバーレイ。
 *
 * 対象アプリがスクリーンショットを禁止していても位置合わせができる。
 *
 * 2 つのモードがある。
 * - 1 つだけ: 指定したボタンのマーカーだけを動かす。ほかの設定済みボタンは灰色の輪郭で出す
 * - まとめて: 登録済みの全ボタンのマーカーを出し、全部動かしてから一度に確定する
 */
class CalibrationOverlay : Service() {

    companion object {
        const val EXTRA_KEYCODE = "keyCode"
        const val EXTRA_LABEL = "label"
        const val EXTRA_HOLD = "hold"
        const val EXTRA_ALL = "all"

        fun start(context: Context, keyCode: Int, label: String, hold: Boolean) {
            context.startService(
                Intent(context, CalibrationOverlay::class.java)
                    .putExtra(EXTRA_KEYCODE, keyCode)
                    .putExtra(EXTRA_LABEL, label)
                    .putExtra(EXTRA_HOLD, hold)
            )
        }

        /** 登録済みの全ボタンをまとめて位置指定する */
        fun startAll(context: Context) {
            context.startService(
                Intent(context, CalibrationOverlay::class.java).putExtra(EXTRA_ALL, true)
            )
        }
    }

    private class Marker(
        val keyCode: Int,
        val label: String,
        val view: MarkerView,
        val params: WindowManager.LayoutParams,
    )

    private lateinit var wm: WindowManager
    private val markers = mutableListOf<Marker>()

    /** 微調整ボタンと座標表示の対象。最後に触ったマーカー */
    private var selected: Marker? = null
    private var panel: View? = null
    private var readout: android.widget.TextView? = null

    /** 設定済みボタンを薄く表示するためのビュー群 */
    private val ghosts = mutableListOf<View>()

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    /** 放置されたオーバーレイが残り続けないようにする */
    private val timeout = Runnable {
        Toast.makeText(this, "時間切れのため位置指定を中止しました", Toast.LENGTH_SHORT).show()
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf(); return START_NOT_STICKY
        }

        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        // 位置指定中に別の位置指定を始めると、サービスは作り直されずに
        // ここへもう一度来る。前のマーカーを外さないと参照を失って消せなくなる
        removeViews()

        if (intent.getBooleanExtra(EXTRA_ALL, false)) {
            if (!showAllMarkers()) {
                Toast.makeText(this, "先にボタンを追加してください", Toast.LENGTH_SHORT).show()
                stopSelf()
                return START_NOT_STICKY
            }
            showPanel("全部を確定") { confirmAll() }
        } else {
            val keyCode = intent.getIntExtra(EXTRA_KEYCODE, 0)
            val label = intent.getStringExtra(EXTRA_LABEL) ?: ""
            val hold = intent.getBooleanExtra(EXTRA_HOLD, false)
            showGhosts(exceptKeyCode = keyCode)
            val existing = MappingStore(this).find(keyCode)
            addMarker(keyCode, label, existing?.let { it.normX to it.normY }, unsetIndex = 0)
            showPanel("この位置で確定") { confirmSingle(keyCode, label, hold) }
        }
        select(markers.first())
        armTimeout()
        return START_NOT_STICKY
    }

    private fun armTimeout() {
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, IDLE_TIMEOUT_MS)
    }

    /**
     * 既に設定済みのボタンを灰色の輪郭で表示する。
     * ストップボタンを等間隔に並べたいときなどに位置の目安になる。
     * 操作対象ではないのでタッチは一切受け取らない。
     */
    private fun showGhosts(exceptKeyCode: Int) {
        val screen = screenSize()
        val size = dp(56)
        MappingStore(this).resolvedAll()
            .filterNot { it.def.keyCode == exceptKeyCode }
            .forEach { m ->
                val view = GhostView(this, m.def.label)
                val params = WindowManager.LayoutParams(
                    size, size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (m.normX * screen.first).toInt() - size / 2
                    y = (m.normY * screen.second).toInt() - size / 2
                }
                runCatching {
                    wm.addView(view, params)
                    ghosts.add(view)
                }
            }
    }

    /** 登録済みの全ボタンのマーカーを出す。ボタンが 1 つもなければ false */
    private fun showAllMarkers(): Boolean {
        val store = MappingStore(this)
        val buttons = store.buttons().sortedBy { it.label }
        if (buttons.isEmpty()) return false
        val coords = store.activeProfile().coords
        var unset = 0
        buttons.forEach { def ->
            val coord = coords[def.keyCode]
            addMarker(def.keyCode, def.label, coord, unsetIndex = if (coord == null) unset++ else 0)
        }
        return true
    }

    /**
     * ドラッグできるマーカーを 1 つ出す。
     * 座標が未設定なら画面中央付近から始める。まとめて出すときに重ならないよう、
     * 未設定のものは unsetIndex に応じて 3 列に並べる。
     */
    private fun addMarker(keyCode: Int, label: String, coord: Pair<Float, Float>?, unsetIndex: Int) {
        val markerView = MarkerView(this, label)
        val size = dp(56)
        val screen = screenSize()
        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // LAYOUT_IN_SCREEN / NO_LIMITS を付けないと y がステータスバーを
            // 含まない座標系になり、dispatchGesture の絶対座標とズレる。
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (coord != null) {
                // 再調整のときは現在位置から始める
                x = (coord.first * screen.first).toInt() - size / 2
                y = (coord.second * screen.second).toInt() - size / 2
            } else {
                val gap = dp(72)
                x = screen.first / 2 - size / 2 + (unsetIndex % 3 - 1) * gap
                y = screen.second / 2 - size / 2 + (unsetIndex / 3) * gap
            }
        }
        val marker = Marker(keyCode, label, markerView, params)

        markerView.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0; private var startY = 0
            private var touchX = 0f; private var touchY = 0f

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                armTimeout()
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        select(marker)
                        startX = params.x; startY = params.y
                        touchX = e.rawX; touchY = e.rawY
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = startX + (e.rawX - touchX).toInt()
                        params.y = startY + (e.rawY - touchY).toInt()
                        wm.updateViewLayout(v, params)
                        updateReadout()
                    }
                }
                return true
            }
        })

        wm.addView(markerView, params)
        markers.add(marker)
    }

    private fun select(marker: Marker) {
        selected = marker
        markers.forEach { it.view.active = (it === marker) }
        updateReadout()
    }

    /**
     * マーカーの中心を 0.0〜1.0 に正規化して返す。
     * params.x/y ではなく実際の画面座標を使う。
     * ウィンドウのインセット処理に左右されないため確実。
     */
    private fun centerOf(marker: Marker): Pair<Float, Float> {
        val screen = screenSize()
        val loc = IntArray(2)
        marker.view.getLocationOnScreen(loc)
        val cx = (loc[0] + marker.view.width / 2f) / screen.first
        val cy = (loc[1] + marker.view.height / 2f) / screen.second
        return cx.coerceIn(0f, 1f) to cy.coerceIn(0f, 1f)
    }

    private fun confirmSingle(keyCode: Int, label: String, hold: Boolean) {
        val (cx, cy) = centerOf(markers.first())
        val store = MappingStore(this)
        // ボタン定義は全プロファイル共通、座標は選択中プロファイルにだけ入る
        // 登録済みなら接触時間などはそのまま残す（作り直すと既定の 40ms に戻ってしまう）
        val existing = store.buttons().firstOrNull { it.keyCode == keyCode }
        store.upsertButton(
            existing?.copy(label = label, hold = hold)
                ?: ButtonDef(keyCode = keyCode, label = label, hold = hold)
        )
        store.setCoords(mapOf(keyCode to (cx to cy)))
        Toast.makeText(
            this,
            "[%s] %s を (%.3f, %.3f) に設定".format(store.activeProfile().name, label, cx, cy),
            Toast.LENGTH_SHORT
        ).show()
        stopSelf()
    }

    private fun confirmAll() {
        val store = MappingStore(this)
        store.setCoords(markers.associate { it.keyCode to centerOf(it) })
        Toast.makeText(
            this,
            "[%s] %d 個の位置を設定".format(store.activeProfile().name, markers.size),
            Toast.LENGTH_SHORT
        ).show()
        stopSelf()
    }

    private fun showPanel(confirmLabel: String, onConfirm: () -> Unit) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(230, 20, 20, 20))
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }

        readout = android.widget.TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
        }
        container.addView(readout)

        // 1px 単位の微調整。ドラッグだけでは目押し位置を詰めきれないため。
        // 対象は選択中（最後に触った）のマーカー
        val nudge = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        nudge.addView(nudgeButton("←", -1, 0))
        nudge.addView(nudgeButton("→", 1, 0))
        nudge.addView(nudgeButton("↑", 0, -1))
        nudge.addView(nudgeButton("↓", 0, 1))
        container.addView(nudge)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(Button(this).apply {
            text = confirmLabel
            setOnClickListener { onConfirm() }
        })
        actions.addView(Button(this).apply {
            text = "中止"
            setOnClickListener { stopSelf() }
        })
        container.addView(actions)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // フォーカスを奪うと元アプリの入力処理に影響するため NOT_FOCUSABLE を付ける
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }

        wm.addView(container, params)
        panel = container
        updateReadout()
    }

    private fun nudgeButton(label: String, dx: Int, dy: Int) = Button(this).apply {
        text = label
        setPadding(dp(6), 0, dp(6), 0)
        minWidth = dp(48)
        setOnClickListener {
            val m = selected ?: return@setOnClickListener
            m.params.x += dx; m.params.y += dy
            wm.updateViewLayout(m.view, m.params)
            armTimeout()
            updateReadout()
        }
    }

    /** 選択中マーカーの中心座標を画面に出す。指で隠れる位置を数値で確認できるように */
    private fun updateReadout() {
        val m = selected ?: return
        val t = readout ?: return
        m.view.post {
            val loc = IntArray(2)
            m.view.getLocationOnScreen(loc)
            val screen = screenSize()
            val px = loc[0] + m.view.width / 2
            val py = loc[1] + m.view.height / 2
            t.text = "%s  中心: %d, %d px   (%.4f, %.4f)".format(
                m.label, px, py, px.toFloat() / screen.first, py.toFloat() / screen.second
            )
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        val bounds = wm.currentWindowMetrics.bounds
        return Pair(bounds.width(), bounds.height())
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        if (::wm.isInitialized) removeViews()
        super.onDestroy()
    }

    private fun removeViews() {
        markers.forEach { runCatching { wm.removeView(it.view) } }
        panel?.let { runCatching { wm.removeView(it) } }
        ghosts.forEach { runCatching { wm.removeView(it) } }
        markers.clear()
        selected = null
        panel = null
        readout = null
        ghosts.clear()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /**
     * 十字と円で狙点を示すマーカー。
     * 選択中（微調整の対象）は水色、それ以外は橙で塗る。
     */
    private class MarkerView(context: Context, private val label: String) : View(context) {
        var active: Boolean = false
            set(value) {
                field = value
                invalidate()
            }

        private val selectedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 0, 200, 255)
        }
        private val otherFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(90, 255, 150, 0)
        }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; strokeWidth = 3f
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 26f; textAlign = Paint.Align.CENTER
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            canvas.drawCircle(cx, cy, width / 2f - 2f, if (active) selectedFill else otherFill)
            canvas.drawLine(cx, cy - 18f, cx, cy + 18f, line)
            canvas.drawLine(cx - 18f, cy, cx + 18f, cy, line)
            canvas.drawText(label, cx, height - 4f, text)
        }
    }

    /**
     * 設定済みボタンの位置を示す輪郭だけのマーカー。
     * 調整中のマーカーと区別するため塗りつぶさず灰色にしている。
     */
    private class GhostView(context: Context, private val label: String) : View(context) {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 200, 200, 200)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 200, 200, 200)
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 220, 220, 220)
            textSize = 24f
            textAlign = Paint.Align.CENTER
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            canvas.drawCircle(cx, cy, width / 2f - 2f, ring)
            canvas.drawCircle(cx, cy, 4f, dot)
            canvas.drawText(label, cx, height - 4f, text)
        }
    }
}

/** 操作がないままこの時間が過ぎたらオーバーレイを自動で閉じる */
private const val IDLE_TIMEOUT_MS = 60_000L
