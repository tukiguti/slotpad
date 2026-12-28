package com.slotpad

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.*

/**
 * 設定画面。
 *
 * キー学習をダイアログではなく Activity 本体でやる。
 * ダイアログ表示中はキーイベントがダイアログのウィンドウに飛ぶため、
 * Activity の dispatchKeyEvent を素通りしてボタンのクリック（＝キャンセル）
 * として解釈されてしまうため。
 */
class MainActivity : Activity() {

    private lateinit var store: MappingStore
    private lateinit var list: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var monitorView: TextView
    private lateinit var learnPanel: LinearLayout
    private lateinit var learnLabel: TextView
    private lateinit var profilePicker: Button
    private lateinit var timingButton: Button
    private lateinit var buttonPicker: Button

    /** 選択中のボタン。sortedButtons() のインデックス */
    private var selectedButtonIndex: Int = 0
    private lateinit var normalPanel: LinearLayout

    /** 学習モード中の状態。null なら通常モード */
    private var learnState: LearnState? = null

    private data class LearnState(val label: String, val hold: Boolean)

    /** サービス停止中にレバーの軸入力を見るための検出器 */
    private val lever = LeverDetector()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // タイトルバーは出さない。Android 15 以降では画面が端まで広がり、
        // タイトルバーが先頭のボタンに重なって押しにくくなるため
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        store = MappingStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }

        statusView = TextView(this).apply { textSize = 13f }
        root.addView(statusView)

        // ---- 入力モニタ（常時表示）----
        monitorView = TextView(this).apply {
            textSize = 15f
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.argb(255, 245, 245, 245))
            text = "入力待機中 — 物理ボタンを押すとここに表示されます"
            setTextColor(Color.DKGRAY)
        }
        root.addView(monitorView)

        // ---- 学習モードのパネル（通常は非表示）----
        learnPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(16), dp(12), dp(16))
            setBackgroundColor(Color.argb(255, 255, 245, 205))
        }
        learnLabel = TextView(this).apply { textSize = 16f }
        learnPanel.addView(learnLabel)
        learnPanel.addView(Button(this).apply {
            text = "学習をやめる"
            setOnClickListener { cancelLearn() }
        })
        root.addView(learnPanel)

        // ---- 通常時の操作一式 ----
        normalPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        normalPanel.addView(Button(this).apply {
            text = "ユーザー補助の設定を開く"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        normalPanel.addView(Button(this).apply {
            text = "他アプリの上に表示を許可"
            setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        })

        normalPanel.addView(divider())
        normalPanel.addView(TextView(this).apply {
            text = "プロファイル（対象アプリごとの座標セット）"
            textSize = 13f
            setTextColor(Color.GRAY)
            setPadding(0, dp(10), 0, dp(4))
        })

        // Spinner は setSelection() が onItemSelected を非同期で発火するため、
        // refresh() 内の選択復元が遅れて届いてユーザーの選択を巻き戻してしまう。
        // 通常のボタン＋選択ダイアログに置き換えている。
        profilePicker = Button(this).apply {
            isAllCaps = false
            setOnClickListener { pickProfile() }
        }
        normalPanel.addView(profilePicker)

        normalPanel.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(context).apply {
                text = "新規"; setOnClickListener { newProfile(false) }
            })
            addView(Button(context).apply {
                text = "複製"; setOnClickListener { newProfile(true) }
            })
            addView(Button(context).apply {
                text = "名前"; setOnClickListener { renameProfile() }
            })
            addView(Button(context).apply {
                text = "削除"; setOnClickListener { deleteProfile() }
            })
        })
        timingButton = Button(this).apply {
            isAllCaps = false
            setOnClickListener { editTiming() }
        }
        normalPanel.addView(timingButton)

        normalPanel.addView(divider())
        normalPanel.addView(Button(this).apply {
            text = "＋ ボタンを追加 / 既存ボタンを再設定"
            setOnClickListener { startAddButton() }
        })

        normalPanel.addView(divider())
        normalPanel.addView(TextView(this).apply {
            text = "登録済みのボタン"
            textSize = 13f
            setTextColor(Color.GRAY)
            setPadding(0, dp(10), 0, dp(4))
        })

        // 操作対象は選択ダイアログで選ぶ。
        // リスト内にボタンをネストするのはタップが通らないためやめた。
        buttonPicker = Button(this).apply {
            isAllCaps = false
            setOnClickListener { pickButton() }
        }
        normalPanel.addView(buttonPicker)

        normalPanel.addView(Button(this).apply {
            text = "選択したボタンの位置を設定"
            setOnClickListener {
                currentButton()?.let { confirmCalibration(it.keyCode, it.label, it.hold) }
                    ?: toast("ボタンを選択してください")
            }
        })
        normalPanel.addView(Button(this).apply {
            text = "全ボタンの位置をまとめて設定"
            setOnClickListener { confirmCalibrationAll() }
        })
        normalPanel.addView(Button(this).apply {
            text = "選択したボタンの設定を変更"
            setOnClickListener {
                currentButton()?.let { editButton(it) } ?: toast("ボタンを選択してください")
            }
        })
        normalPanel.addView(Button(this).apply {
            text = "選択したボタンを削除"
            setOnClickListener {
                currentButton()?.let { confirmDelete(it) } ?: toast("ボタンを選択してください")
            }
        })

        // 一覧は表示専用（タッチ判定を持たせない）
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        normalPanel.addView(list)

        root.addView(normalPanel)

        // ScrollView の子は既定が MATCH_PARENT/MATCH_PARENT になり、
        // 高さがビューポートに固定されて下側の行が触れなくなる。
        // 明示的に WRAP_CONTENT にする。
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            // Android 15 以降はステータスバーやナビゲーションバーの下まで
            // 画面が広がるので、その分だけ内側に寄せる
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
            addView(
                root,
                android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            )
        })
        matchStatusBarToTheme()
    }

    /** 明るいテーマのときは、ステータスバーの時刻やアイコンを暗い色にする */
    private fun matchStatusBarToTheme() {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        // Android 14 以前はステータスバーに色が付いているので、既定のままにする
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        window.insetsController?.setSystemBarsAppearance(if (night) 0 else light, light)
    }

    override fun onResume() {
        super.onResume()
        // オーバーレイから戻ったときに学習モードが残らないようにする
        if (learnState != null) cancelLearn()
        // サービス動作中は、ボタンもレバーもサービスが受け取ってここへ渡してくる。
        // その間サービスはタップを合成しない
        SlotInputService.settingsMonitor = serviceMonitor
        refresh()
    }

    override fun onPause() {
        // 外し忘れると、対象アプリでボタンを押してもタップにならない
        SlotInputService.settingsMonitor = null
        if (learnState != null) cancelLearn()
        super.onPause()
    }

    private val serviceMonitor = object : SlotInputService.SettingsMonitor {
        override fun onKey(keyCode: Int, device: android.view.InputDevice?) {
            showKeyInput(keyCode, device)
            onLearnInput(keyCode)
        }

        override fun onLever(tilted: Boolean) {
            showLeverInput(tilted)
            if (tilted) onLearnInput(LEVER_KEYCODE)
        }
    }

    // ---- キー入力 ----

    /**
     * サービスが止まっているときは、ゲームパッドのボタンは dispatchKeyEvent で拾う。
     * 学習モード中は BACK 以外のすべてを消費して、ダイアログや
     * フォーカス移動に横取りされないようにする。
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            showKeyInput(event.keyCode, event.device)

            if (learnState != null && event.keyCode != KeyEvent.KEYCODE_BACK) {
                onLearnInput(normalizeKeyCode(event.keyCode))
                return true
            }
        }

        // 学習モード中はキーを一切下に流さない（BACK で中断）
        if (learnState != null) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                cancelLearn()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * サービスが止まっているとき（または Android 13 以前）は
     * レバーの軸入力がここに届く。
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (lever.update(event)) {
            showLeverInput(lever.tilted, describeSource(event.device))
            if (lever.tilted && learnState != null) onLearnInput(LEVER_KEYCODE)
        }
        if (event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    private fun showKeyInput(keyCode: Int, device: android.view.InputDevice?) {
        monitorView.text = "最後の入力: ${keyCodeName(keyCode)}  (code=$keyCode)\n" +
            describeSource(device)
        monitorView.setTextColor(Color.parseColor("#0057B8"))
    }

    private fun showLeverInput(tilted: Boolean, source: String = "どの方向でも同じ入力として扱います") {
        monitorView.text = "最後の入力: LEVER  (${if (tilted) "倒した" else "戻した"})\n$source"
        monitorView.setTextColor(Color.parseColor("#0057B8"))
    }

    private fun describeSource(d: android.view.InputDevice?): String {
        d ?: return "デバイス不明"
        val kinds = buildList {
            if (d.supportsSource(android.view.InputDevice.SOURCE_GAMEPAD)) add("GAMEPAD")
            if (d.supportsSource(android.view.InputDevice.SOURCE_JOYSTICK)) add("JOYSTICK")
            if (d.supportsSource(android.view.InputDevice.SOURCE_KEYBOARD)) add("KEYBOARD")
        }
        return "${d.name} [${kinds.joinToString("/").ifEmpty { "?" }}]"
    }

    // ---- ボタン追加 ----

    private fun startAddButton() {
        val labelInput = EditText(this).apply {
            hint = "例: 左STOP"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val holdCheck = CheckBox(this).apply { text = "押している間タッチし続ける" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
            addView(labelInput); addView(holdCheck)
        }
        // 名前入力だけはダイアログでよい（キー学習はこの後、本体側でやる）
        android.app.AlertDialog.Builder(this)
            .setTitle("ボタン名を入力")
            .setView(box)
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("次へ") { _, _ ->
                enterLearn(
                    labelInput.text.toString().ifBlank { "ボタン" },
                    holdCheck.isChecked
                )
            }
            .show()
    }

    private fun enterLearn(label: String, hold: Boolean) {
        learnState = LearnState(label, hold)
        learnLabel.text = "「$label」に割り当てたい物理ボタンを押すか、レバーを倒してください\n\n" +
            "（戻るキーで中断）"
        learnPanel.visibility = View.VISIBLE
        normalPanel.visibility = View.GONE
    }

    private fun cancelLearn() {
        learnState = null
        learnPanel.visibility = View.GONE
        normalPanel.visibility = View.VISIBLE
    }

    /** 学習中の入力。Activity 自身とサービスの両方から呼ばれる */
    private fun onLearnInput(keyCode: Int) {
        val state = learnState ?: return
        if (keyCode in EXCLUDED) {
            toast("そのキーは割り当てできません")
        } else {
            finishLearn(state, keyCode)
        }
    }

    private fun finishLearn(state: LearnState, keyCode: Int) {
        cancelLearn()
        val existing = store.buttons().firstOrNull { it.keyCode == keyCode }

        if (existing == null) {
            // 新規登録
            store.upsertButton(ButtonDef(keyCode, state.label, state.hold))
            refresh()
            confirmCalibration(keyCode, state.label, state.hold)
            return
        }

        // 既に登録済み。ボタン定義は全プロファイル共通なので、
        // 別プロファイルで座標を入れ直したいだけ、というのが普通の使い方。
        // ここで打ち切らず座標設定へ進める。
        if (existing.label == state.label && existing.hold == state.hold) {
            toast("「${existing.label}」の座標を設定します")
            confirmCalibration(existing.keyCode, existing.label, existing.hold)
            return
        }

        // 名前や HOLD が違う場合だけ、上書きするか確認する
        android.app.AlertDialog.Builder(this)
            .setTitle("既に登録されています")
            .setMessage(
                "${existing.keyName()} は「${existing.label}」として登録済みです。\n\n" +
                    "名前を「${state.label}」に変更しますか？\n" +
                    "（ボタン名と HOLD 設定は全プロファイル共通です。\n" +
                    "　座標は現在のプロファイルにだけ保存されます）"
            )
            .setNeutralButton("キャンセル", null)
            .setNegativeButton("変更しない") { _, _ ->
                confirmCalibration(existing.keyCode, existing.label, existing.hold)
            }
            .setPositiveButton("変更する") { _, _ ->
                store.upsertButton(existing.copy(label = state.label, hold = state.hold))
                refresh()
                confirmCalibration(keyCode, state.label, state.hold)
            }
            .show()
    }

    private fun confirmCalibration(keyCode: Int, label: String, hold: Boolean) {
        val name = keyCodeName(keyCode)
        val message = TextView(this).apply {
            text = "$label → $name\nプロファイル: ${store.activeProfile().name}\n\n" +
                "「開始」でマーカーが出ます。対象アプリに切り替えて、\n" +
                "押したい位置にドラッグしてから「この位置で確定」を押してください。"
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("座標を指定")
            .setView(message)
            .setNegativeButton("あとで", null)
            .setPositiveButton("開始") { _, _ ->
                if (!Settings.canDrawOverlays(this)) {
                    toast("先に「他アプリの上に表示」を許可してください")
                } else {
                    CalibrationOverlay.start(this, keyCode, label, hold)
                    moveTaskToBack(true)
                }
            }
            .show()
    }

    private fun confirmCalibrationAll() {
        val buttons = store.buttons()
        if (buttons.isEmpty()) {
            toast("先にボタンを追加してください")
            return
        }
        val message = TextView(this).apply {
            text = "${buttons.size} 個のボタン\nプロファイル: ${store.activeProfile().name}\n\n" +
                "「開始」で全ボタンのマーカーが出ます。対象アプリに切り替えて、\n" +
                "それぞれドラッグしてから「全部を確定」を押してください。\n" +
                "矢印での微調整は、最後に触ったマーカー（水色）に効きます。"
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("まとめて座標を指定")
            .setView(message)
            .setNegativeButton("あとで", null)
            .setPositiveButton("開始") { _, _ ->
                if (!Settings.canDrawOverlays(this)) {
                    toast("先に「他アプリの上に表示」を許可してください")
                } else {
                    CalibrationOverlay.startAll(this)
                    moveTaskToBack(true)
                }
            }
            .show()
    }

    // ---- プロファイル ----

    private fun newProfile(copy: Boolean) {
        val input = EditText(this).apply {
            hint = if (copy) "例: SBJ（コピー）" else "例: スマスロSBJ"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        dialog(if (copy) "現在の設定を複製" else "新しいプロファイル", input, "作成") {
            val created = store.addProfile(
                input.text.toString().ifBlank { "プロファイル" },
                copyFrom = if (copy) store.activeProfile() else null
            )
            store.setActiveProfile(created.id)
            refresh()
        }
    }

    private fun renameProfile() {
        val current = store.activeProfile()
        val input = EditText(this).apply {
            setText(current.name); inputType = InputType.TYPE_CLASS_TEXT
        }
        dialog("名前を変更", input, "保存") {
            store.renameProfile(current.id, input.text.toString().ifBlank { current.name })
            refresh()
        }
    }

    /**
     * 続けて押したときの時間を、選択中プロファイルだけ変える。
     * スライド打ちやほぼ同時押しを読み落とすアプリ向け
     */
    private fun editTiming() {
        val current = store.activeProfile()
        val range = Profile.TIMING_RANGE_MS
        fun label(s: String) = TextView(this).apply {
            text = s; textSize = 13f; setTextColor(Color.GRAY); setPadding(0, dp(12), 0, 0)
        }
        val touchInput = EditText(this).apply {
            setText(current.minTouchMs.toString()); inputType = InputType.TYPE_CLASS_NUMBER
        }
        val gapInput = EditText(this).apply {
            setText(current.minGapMs.toString()); inputType = InputType.TYPE_CLASS_NUMBER
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = "プロファイル: ${current.name}\n" +
                    "スライド打ちやほぼ同時押しで反応しないボタンがあるなら、" +
                    "両方を 80〜120 くらいに上げてみてください。" +
                    "長くするほど、続けて押したボタンが遅れて届きます。" +
                    "1 つずつ押すときは遅れません。"
                textSize = 13f
            })
            addView(label("指を下ろしている時間 (ms)　既定 ${Profile.DEFAULT_MIN_TOUCH_MS}"))
            addView(touchInput)
            addView(label("離してから次に押すまでの間隔 (ms)　既定 ${Profile.DEFAULT_MIN_GAP_MS}"))
            addView(gapInput)
            addView(label("${range.first}〜${range.last} の範囲で指定します"))
        }
        dialog("続けて押したときの時間", box, "保存") {
            store.setTiming(
                touchInput.text.toString().toLongOrNull() ?: current.minTouchMs,
                gapInput.text.toString().toLongOrNull() ?: current.minGapMs,
            )
            refresh()
            toast("保存しました")
        }
    }

    private fun deleteProfile() {
        val current = store.activeProfile()
        val message = TextView(this).apply {
            text = "「${current.name}」の座標をすべて削除します。\nボタンの登録自体は残ります。"
        }
        dialog("プロファイルを削除", message, "削除") {
            if (!store.removeProfile(current.id)) toast("最後の 1 つは削除できません")
            refresh()
        }
    }

    // ---- 表示更新 ----

    private fun refresh() {
        val active = store.activeProfile()
        val profiles = store.profiles()

        statusView.text = buildString {
            append(if (SlotInputService.isRunning) "● サービス動作中" else "○ サービス停止中")
            append("　")
            append(
                if (Settings.canDrawOverlays(this@MainActivity)) "● オーバーレイ許可済み"
                else "○ オーバーレイ未許可"
            )
        }

        profilePicker.text = "プロファイル: ${active.name}　（${profiles.size}件）▼"
        timingButton.text = "続けて押したときの時間: 指 ${active.minTouchMs}ms / 間隔 ${active.minGapMs}ms"

        list.removeAllViews()
        val buttons = sortedButtons()

        buttonPicker.text = if (buttons.isEmpty()) {
            "対象ボタン: なし"
        } else {
            selectedButtonIndex = selectedButtonIndex.coerceIn(0, buttons.size - 1)
            val b = buttons[selectedButtonIndex]
            "対象ボタン: ${b.label}  (${b.keyName()}) ▼"
        }

        if (buttons.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "\nまだボタンが登録されていません"
                setTextColor(Color.GRAY)
            })
            return
        }

        // 表示専用。タッチは受け取らない
        buttons.forEach { def ->
            val coord = active.coords[def.keyCode]
            list.addView(TextView(this).apply {
                text = buildString {
                    append("・").append(def.label).append("  ").append(def.keyName())
                    append("\n　　")
                    if (coord == null) append("このプロファイルでは未設定")
                    else append("(%.3f, %.3f)".format(coord.first, coord.second))
                    if (def.hold) append("  HOLD") else append("  ${def.tapDurationMs}ms")
                }
                textSize = 13f
                setPadding(0, dp(6), 0, dp(6))
                setTextColor(if (coord == null) Color.GRAY else Color.DKGRAY)
            })
        }
    }

    /**
     * ボタン名・HOLD・タップ時間をあとから変更する。
     * いずれも全プロファイル共通の設定（座標だけがプロファイル別）。
     */
    private fun editButton(def: ButtonDef) {
        val labelInput = EditText(this).apply {
            setText(def.label)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val holdCheck = CheckBox(this).apply {
            text = "押している間タッチし続ける（HOLD）"
            isChecked = def.hold
        }
        val durationLabel = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.GRAY)
            setPadding(0, dp(12), 0, 0)
        }
        val durationInput = EditText(this).apply {
            setText(def.tapDurationMs.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
        }

        fun syncDurationVisibility() {
            val on = !holdCheck.isChecked
            durationLabel.text = if (on) {
                "タップの接触時間 (ms)　取りこぼすなら 60〜80 に上げる"
            } else {
                "HOLD 中は接触時間の設定は使われません"
            }
            durationInput.isEnabled = on
        }
        holdCheck.setOnCheckedChangeListener { _, _ -> syncDurationVisibility() }
        syncDurationVisibility()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
            addView(TextView(context).apply {
                text = "キー: ${def.keyName()}  (code=${def.keyCode})"
                textSize = 13f
                setTextColor(Color.GRAY)
            })
            addView(labelInput)
            addView(holdCheck)
            addView(durationLabel)
            addView(durationInput)
        }

        android.app.AlertDialog.Builder(this)
            .setTitle("ボタンの設定")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("保存") { _, _ ->
                val ms = durationInput.text.toString().toLongOrNull()
                    ?.coerceIn(10L, 500L) ?: def.tapDurationMs
                store.upsertButton(
                    ButtonDef(
                        keyCode = def.keyCode,
                        label = labelInput.text.toString().ifBlank { def.label },
                        hold = holdCheck.isChecked,
                        tapDurationMs = ms,
                    )
                )
                refresh()
                toast("保存しました")
            }
            .show()
    }

    private fun pickProfile() {
        val profiles = store.profiles()
        val active = store.activeProfile()
        val names = profiles.map {
            (if (it.id == active.id) "● " else "　") + it.name + "  (${it.coords.size}点)"
        }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("プロファイルを選択")
            .setItems(names) { _, which ->
                store.setActiveProfile(profiles[which].id)
                refresh()
            }
            .setNegativeButton("閉じる", null)
            .show()
    }

    private fun pickButton() {
        val buttons = sortedButtons()
        if (buttons.isEmpty()) {
            toast("先にボタンを追加してください")
            return
        }
        val active = store.activeProfile()
        val names = buttons.mapIndexed { i, b ->
            val mark = if (i == selectedButtonIndex) "● " else "　"
            val coord = active.coords[b.keyCode]
            val where = if (coord == null) "未設定"
            else "(%.3f, %.3f)".format(coord.first, coord.second)
            "$mark${b.label}  (${b.keyName()})  $where"
        }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("対象ボタンを選択")
            .setItems(names) { _, which ->
                selectedButtonIndex = which
                refresh()
            }
            .setNegativeButton("閉じる", null)
            .show()
    }

    private fun sortedButtons() = store.buttons().sortedBy { it.label }

    private fun currentButton(): ButtonDef? = sortedButtons().getOrNull(selectedButtonIndex)

    private fun confirmDelete(def: ButtonDef) {
        android.app.AlertDialog.Builder(this)
            .setTitle("削除の確認")
            .setMessage("「${def.label}」を削除します。\n全プロファイルの座標も消えます。")
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("削除") { _, _ ->
                store.removeButton(def.keyCode)
                refresh()
            }
            .show()
    }

    // ---- 小物 ----

    private fun dialog(title: String, content: View, positive: String, onOk: () -> Unit) {
        android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(12), dp(20), 0)
                addView(content)
            })
            .setNegativeButton("キャンセル", null)
            .setPositiveButton(positive) { _, _ -> onOk() }
            .show()
    }

    private fun divider() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        setBackgroundColor(Color.LTGRAY)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        val EXCLUDED = setOf(
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_POWER,
        )
    }
}
