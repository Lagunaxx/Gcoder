package com.example.ui.components.gl

/**
 * Lightweight live HUD readout updated during smooth feedrate-based playback.
 */
data class LiveCutterHud(
    val x: Double,
    val y: Double,
    val z: Double,
    val toolD: Double,
    val feedMmPerMin: Double,
    val isRapid: Boolean,
    val isDrill: Boolean,
    val stepIndex: Int,
    val stepT: Double
)

/**
 * Zero-recomposition bridge between the playback coroutine in ViewModel and the GL renderer
 * inside Touch3DView. Delivers atomic (workpiece + cutter) commits straight to the GL thread.
 */
class CncPlaybackBridge {
    interface Listener {
        fun onBaseWorkpiece(mesh: WorkpieceMesh, pose: CutterPose)
        fun onPatchAndCutter(patch: WorkpiecePatch?, pose: CutterPose)
        fun onCutterOnly(pose: CutterPose)
    }

    @Volatile
    var listener: Listener? = null

    /** True while live dirty-patch playback is actively driving the GL workpiece VBOs. */
    @Volatile
    var isDrivingWorkpiece: Boolean = false

    fun emitBase(mesh: WorkpieceMesh, pose: CutterPose) {
        isDrivingWorkpiece = true
        listener?.onBaseWorkpiece(mesh, pose)
    }

    fun emitPatch(patch: WorkpiecePatch?, pose: CutterPose) {
        listener?.onPatchAndCutter(patch, pose)
    }

    fun emitCutter(pose: CutterPose) {
        listener?.onCutterOnly(pose)
    }
}
