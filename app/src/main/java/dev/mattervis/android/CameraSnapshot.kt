package dev.mattervis.android

/**
 * Rotation and zoom of the viewer, tied to the exact [structure] instance and effective [mode] it was captured for.
 * Held in memory only (never persisted, never put in a Binder bundle).
 */
internal class CameraSnapshot(
    val structure: Structure,
    val mode: DisplayMode,
    val view: ViewTransform.Snapshot,
) {
    fun matches(other: Structure?, effectiveMode: DisplayMode): Boolean =
        other != null && other === structure && effectiveMode == mode
}
