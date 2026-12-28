package com.slotpad

import android.content.Context
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * レバー用の仮想キーコード。実在するキーコードと重ならない値にしている。
 *
 * レバーはどの方向に倒しても同じ 1 つの入力として扱う。
 * Zero Delay のレバーはジョイスティック軸（MotionEvent）で届くことが多いが、
 * 十字キー（DPAD）のキーとして届く製品もあるため、両方をここに寄せる。
 */
const val LEVER_KEYCODE = 100_000

private val LEVER_DPAD_KEYS = setOf(
    KeyEvent.KEYCODE_DPAD_UP,
    KeyEvent.KEYCODE_DPAD_DOWN,
    KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT,
)

/** 十字キーの 4 方向はレバーとして扱う */
fun normalizeKeyCode(keyCode: Int): Int =
    if (keyCode in LEVER_DPAD_KEYS) LEVER_KEYCODE else keyCode

fun keyCodeName(keyCode: Int): String =
    if (keyCode == LEVER_KEYCODE) "LEVER"
    else KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")

/**
 * 物理ボタンの定義。プロファイルをまたいで共通。
 *
 * コントローラーは 1 台しかない想定なので、
 * 「左STOP がどのキーコードか」はアプリが変わっても変わらない。
 */
data class ButtonDef(
    val keyCode: Int,
    val label: String,
    /** true なら押している間タッチし続ける（長押し演出ボタン用） */
    val hold: Boolean = false,
    /** タップモードでの接触時間。短すぎると取りこぼす機種がある */
    val tapDurationMs: Long = 40L,
) {
    fun keyName(): String = keyCodeName(keyCode)

    fun toJson(): JSONObject = JSONObject().apply {
        put("keyCode", keyCode)
        put("label", label)
        put("hold", hold)
        put("tapDurationMs", tapDurationMs)
    }

    companion object {
        fun fromJson(o: JSONObject) = ButtonDef(
            keyCode = o.getInt("keyCode"),
            label = o.optString("label", ""),
            hold = o.optBoolean("hold", false),
            tapDurationMs = o.optLong("tapDurationMs", 40L),
        )
    }
}

/**
 * 対象アプリごとの座標セット。
 *
 * 座標は 0.0〜1.0 に正規化して持つ。画面解像度や向きが変わっても
 * 比率だけ合っていれば追従できるため。
 */
data class Profile(
    val id: String,
    val name: String,
    /** keyCode -> (normX, normY) */
    val coords: Map<Int, Pair<Float, Float>> = emptyMap(),
    /**
     * 続けて押したときに、指を下ろしている時間の下限 (ms)。
     * スライド打ちやほぼ同時押しを読み落とすアプリでは長くする
     */
    val minTouchMs: Long = DEFAULT_MIN_TOUCH_MS,
    /** 指を離してから次に下ろすまでの時間の下限 (ms) */
    val minGapMs: Long = DEFAULT_MIN_GAP_MS,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("minTouchMs", minTouchMs)
        put("minGapMs", minGapMs)
        put("coords", JSONObject().also { c ->
            coords.forEach { (k, v) ->
                c.put(k.toString(), JSONArray().put(v.first.toDouble()).put(v.second.toDouble()))
            }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): Profile {
            val raw = o.optJSONObject("coords") ?: JSONObject()
            val map = HashMap<Int, Pair<Float, Float>>()
            raw.keys().forEach { key ->
                val arr = raw.getJSONArray(key)
                map[key.toInt()] = Pair(
                    arr.getDouble(0).toFloat(),
                    arr.getDouble(1).toFloat(),
                )
            }
            return Profile(
                id = o.getString("id"),
                name = o.optString("name", "プロファイル"),
                coords = map,
                minTouchMs = o.optLong("minTouchMs", DEFAULT_MIN_TOUCH_MS),
                minGapMs = o.optLong("minGapMs", DEFAULT_MIN_GAP_MS),
            )
        }

        /** 30fps のアプリの 1 フレーム（約 33ms）より長くしてある */
        const val DEFAULT_MIN_TOUCH_MS = 50L
        const val DEFAULT_MIN_GAP_MS = 50L
        val TIMING_RANGE_MS = 20L..500L
    }
}

/** ボタン定義と、選択中プロファイルの座標を合わせた実行時の形 */
data class ResolvedMapping(
    val def: ButtonDef,
    val normX: Float,
    val normY: Float,
)

class MappingStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("slotpad", Context.MODE_PRIVATE)

    // ---- ボタン定義 ----

    fun buttons(): List<ButtonDef> {
        val raw = prefs.getString(KEY_BUTTONS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { ButtonDef.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun upsertButton(def: ButtonDef) {
        val list = buttons().filterNot { it.keyCode == def.keyCode } + def
        saveButtons(list)
    }

    /** ボタンを消すと、全プロファイルの座標も一緒に消える */
    fun removeButton(keyCode: Int) {
        saveButtons(buttons().filterNot { it.keyCode == keyCode })
        saveProfiles(profiles().map { it.copy(coords = it.coords - keyCode) })
    }

    private fun saveButtons(list: List<ButtonDef>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_BUTTONS, arr.toString()).apply()
        bumpVersion()
    }

    // ---- プロファイル ----

    fun profiles(): List<Profile> {
        val raw = prefs.getString(KEY_PROFILES, null)
            ?: return listOf(defaultProfile()).also { saveProfiles(it) }
        val list = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { Profile.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        return list.ifEmpty { listOf(defaultProfile()).also { saveProfiles(it) } }
    }

    fun activeProfile(): Profile {
        val list = profiles()
        val id = prefs.getString(KEY_ACTIVE, null)
        return list.firstOrNull { it.id == id } ?: list.first()
    }

    fun setActiveProfile(id: String) {
        prefs.edit().putString(KEY_ACTIVE, id).apply()
        bumpVersion()
    }

    fun addProfile(name: String, copyFrom: Profile? = null): Profile {
        val created = Profile(
            id = System.currentTimeMillis().toString(),
            name = name,
            coords = copyFrom?.coords ?: emptyMap(),
            minTouchMs = copyFrom?.minTouchMs ?: Profile.DEFAULT_MIN_TOUCH_MS,
            minGapMs = copyFrom?.minGapMs ?: Profile.DEFAULT_MIN_GAP_MS,
        )
        saveProfiles(profiles() + created)
        return created
    }

    fun renameProfile(id: String, name: String) {
        saveProfiles(profiles().map { if (it.id == id) it.copy(name = name) else it })
    }

    /** 最後の 1 つは消させない */
    fun removeProfile(id: String): Boolean {
        val list = profiles()
        if (list.size <= 1) return false
        saveProfiles(list.filterNot { it.id == id })
        if (prefs.getString(KEY_ACTIVE, null) == id) {
            prefs.edit().remove(KEY_ACTIVE).apply()
        }
        bumpVersion()
        return true
    }

    /** 選択中プロファイルに座標を書き込む。まとめて位置指定したときは 1 回で保存する */
    fun setCoords(coords: Map<Int, Pair<Float, Float>>) {
        val active = activeProfile()
        val updated = active.copy(coords = active.coords + coords)
        saveProfiles(profiles().map { if (it.id == active.id) updated else it })
    }

    /** 選択中プロファイルの、続けて押したときの時間を変える */
    fun setTiming(minTouchMs: Long, minGapMs: Long) {
        val active = activeProfile()
        val updated = active.copy(
            minTouchMs = minTouchMs.coerceIn(Profile.TIMING_RANGE_MS),
            minGapMs = minGapMs.coerceIn(Profile.TIMING_RANGE_MS),
        )
        saveProfiles(profiles().map { if (it.id == active.id) updated else it })
    }

    private fun saveProfiles(list: List<Profile>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_PROFILES, arr.toString()).apply()
        bumpVersion()
    }

    private fun defaultProfile() = Profile(id = "default", name = "デフォルト")

    // ---- 実行時の解決 ----

    /**
     * 選択中プロファイルで、そのキーコードが押されたときの座標を返す。
     * このプロファイルに座標が未設定なら null（＝そのボタンは無効）。
     *
     * サービスから毎回呼ばれるので、変更がなければキャッシュを使う。
     */
    fun find(keyCode: Int): ResolvedMapping? {
        if (cacheVersion != prefs.getLong(KEY_VERSION, 0L)) refresh()
        return cache[keyCode]
    }

    /** 選択中プロファイルの (指を下ろしている時間, 次までの間隔) の下限。find() と同じくキャッシュする */
    fun timing(): Pair<Long, Long> {
        if (cacheVersion != prefs.getLong(KEY_VERSION, 0L)) refresh()
        return cachedTiming
    }

    /** 選択中プロファイルで座標が設定済みのボタンを一覧する */
    fun resolvedAll(): List<ResolvedMapping> {
        val coords = activeProfile().coords
        return buttons().mapNotNull { def ->
            coords[def.keyCode]?.let { (x, y) -> ResolvedMapping(def, x, y) }
        }
    }

    private fun refresh() {
        cache = resolvedAll().associateBy { it.def.keyCode }
        cachedTiming = activeProfile().let { it.minTouchMs to it.minGapMs }
        cacheVersion = prefs.getLong(KEY_VERSION, 0L)
    }

    /**
     * 1 ずつ増やす。時刻を使うと同じミリ秒内の 2 回の変更が同じ値になり、
     * サービス側のキャッシュが古いまま残ることがあるため。
     */
    private fun bumpVersion() {
        prefs.edit().putLong(KEY_VERSION, prefs.getLong(KEY_VERSION, 0L) + 1).apply()
    }

    private var cache: Map<Int, ResolvedMapping> = emptyMap()
    private var cachedTiming = Profile.DEFAULT_MIN_TOUCH_MS to Profile.DEFAULT_MIN_GAP_MS
    private var cacheVersion: Long = -1L

    private companion object {
        const val KEY_BUTTONS = "buttons"
        const val KEY_PROFILES = "profiles"
        const val KEY_ACTIVE = "active_profile"
        const val KEY_VERSION = "version"
    }
}
