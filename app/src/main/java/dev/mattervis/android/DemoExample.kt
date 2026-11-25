package dev.mattervis.android

/**
 * The bundled synthetic example offered by "Try example" in the empty state. It is an ordinary CIF: the activity hands
 * it to [SessionController.load] like any picked file, so validation, analysis, recovery and error handling are the
 * same. This object only names the asset and decides when the offer is allowed.
 *
 * The asset is an original, invented structure written for this app: a flat six-membered carbon ring with one
 * chloromethyl side chain whose chlorine (and two hydrogens) sit in two mirror-related conformations (occupancy 0.65
 * and 0.35). It is not experimental data and not taken from any database or publication; it contains no water.
 * The file name is kept from the earlier methyl example.
 */
object DemoExample {
    /** Path inside `app/src/main/assets`. */
    const val ASSET_PATH = "demo/demo-methyl-rotor.cif"

    /** Shown as the source name in Analysis and export names (it is no longer shown above the viewer). */
    const val DISPLAY_NAME = "demo-methyl-rotor.cif"

    /** Path of the retired water-based example. The file must not ship; it is kept only so a test can assert that. */
    const val RETIRED_ASSET_PATH = "demo/demo-two-assemblies.cif"

    /**
     * True only when nothing is open and nothing is busy, and no earlier session is waiting to be recovered
     * (loading the example would replace that kept record). The button is also hidden in every other case.
     */
    fun isOffered(s: SessionController.State): Boolean =
        s.structure == null && !s.busy && !s.canRetryRestore

    /** Starts the load through the normal controller path. [open] opens the asset; a missing asset becomes the usual load error. */
    fun load(controller: SessionController, open: (String) -> java.io.InputStream?) {
        if (!isOffered(controller.state.value)) return
        controller.load(DISPLAY_NAME) { open(ASSET_PATH) }
    }
}
