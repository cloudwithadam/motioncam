package dev.motioncam

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class Mode { Stopped, Arming, Armed, Recording }

/** Live state of the camera service, shown by the UI. Times are wall-clock millis (0 = never). */
data class CamState(
    val mode: Mode = Mode.Stopped,
    val startedAt: Long = 0,
    val armAt: Long = 0,
    val recordingSince: Long = 0,
    val recordingFile: String? = null,
    val lastMotion: Long = 0,
    /** Fraction (0..1) of the picture changing right now; only updates while the camera runs. */
    val motionLevel: Float = 0f,
    val error: String? = null,
    /** e.g. "Landscape, top edge left (auto)". */
    val orientation: String? = null,
)

object CamStore {
    private val _state = MutableStateFlow(CamState())
    val state: StateFlow<CamState> = _state

    fun update(f: (CamState) -> CamState) = _state.update(f)
    fun reset() { _state.value = CamState() }
}
