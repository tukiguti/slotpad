package com.slotpad

import android.view.InputDevice
import android.view.MotionEvent
import kotlin.math.abs

/**
 * ジョイスティック軸の値から、レバーが倒れた／中立に戻ったを検出する。
 *
 * 方向は区別しない。どの軸がどちらに振れても「倒れた」とみなす。
 * 倒れる判定と戻る判定のしきい値を分けて、境目でのばたつきを防ぐ。
 */
class LeverDetector {

    var tilted: Boolean = false
        private set

    /** 状態が変わったときだけ true を返す */
    fun update(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK)) return false
        val peak = AXES.maxOf { abs(event.getAxisValue(it)) }
        val next = if (tilted) peak > RELEASE_THRESHOLD else peak >= TILT_THRESHOLD
        if (next == tilted) return false
        tilted = next
        return true
    }

    fun reset() {
        tilted = false
    }

    private companion object {
        /** Zero Delay は -1/0/1 のデジタル値。ハットスイッチで届く製品もある */
        val AXES = intArrayOf(
            MotionEvent.AXIS_X,
            MotionEvent.AXIS_Y,
            MotionEvent.AXIS_HAT_X,
            MotionEvent.AXIS_HAT_Y,
        )
        const val TILT_THRESHOLD = 0.5f
        const val RELEASE_THRESHOLD = 0.3f
    }
}
