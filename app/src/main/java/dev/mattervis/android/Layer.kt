package dev.mattervis.android

/**
 * The three MatterVis layers exposed by the front end, in navigation order. Switching layers only changes which
 * panel is shown beside the persistent viewport: it never calls Python and never touches the snapshot.
 */
enum class Layer {
    /** View-only controls: Unit cell / As loaded, nested group isolation, camera and appearance. */
    DISPLAY,

    /** Commit the major component through the EffectSession bridge, and export the resulting CIF. */
    OPERATE,

    /** Read-only facts from the current immutable analysis snapshot. */
    ANALYSIS,
}
