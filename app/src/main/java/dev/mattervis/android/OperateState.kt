package dev.mattervis.android

/** Progress of the Operate layer's candidate generation. Generation never changes the source session. */
sealed interface GenerationStatus {
    /** Nothing is running and the last attempt (if any) is not an error. */
    object Idle : GenerationStatus

    /**
     * The solver is running for [request]. There is no percentage: the upstream call is one synchronous solver run,
     * so the UI should show an indeterminate indicator. [cancel][SessionController.cancelGeneration] discards the
     * result but cannot stop a solver that is already running.
     */
    data class Running(val request: CandidateRequest) : GenerationStatus

    /** The last attempt produced nothing. Any earlier ensemble is untouched. [message] is user-facing. */
    data class Failed(val request: CandidateRequest, val code: CandidateErrorCode, val message: String) : GenerationStatus
}

/** What the viewport shows. Selecting never mutates the loaded source or any other candidate. */
enum class Showing {
    /** The structure exactly as loaded. */
    ORIGINAL,

    /** The explicitly selected generated candidate ([SessionController.State.selectedCandidateId]). */
    CANDIDATE,

    /** The result of the legacy single Commit Major action (kept for restored version-1 sessions). */
    LEGACY_COMMIT,
}

/** What an export writes. A choice is never made implicitly except the legacy default described on `beginExport`. */
enum class ExportChoice(val mimeType: String) {
    /** The one selected candidate's CIF. */
    SELECTED_CANDIDATE("chemical/x-cif"),

    /** A ZIP of every generated candidate plus a machine-readable provenance manifest. */
    ALL_CANDIDATES("application/zip"),

    /** The CIF of a committed legacy (version 1) session. */
    LEGACY_COMMIT("chemical/x-cif"),
}
