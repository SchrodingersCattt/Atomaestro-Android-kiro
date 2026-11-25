package dev.mattervis.android

/**
 * Pure (no Android types) model of the Operate panel: form validation, what each control may do for a given
 * [SessionController.State], and the plain-text lines shown. MainActivity only binds views to these results,
 * so they are unit-tested on the JVM.
 */
object OperateForm {
    const val DEFAULT_COUNT = 5
    const val DEFAULT_SEED = 42L

    /** Raw field contents, exactly as typed. */
    data class Input(
        val method: DisorderMethod = DisorderMethod.ENUMERATE,
        val countText: String = DEFAULT_COUNT.toString(),
        val seedText: String = DEFAULT_SEED.toString(),
        /** Only appropriate when the input really means independent assemblies; never assumed. */
        val independentAssemblies: Boolean = false,
        val coupled: Boolean = false,
    )

    /** [request] is non-null only when both fields are valid. Errors are per field so each can be shown on its field. */
    data class Parsed(val request: CandidateRequest?, val countError: String?, val seedError: String?)

    private val DIGITS = Regex("[0-9]+")

    fun parse(input: Input): Parsed {
        val countError = countError(input.countText)
        val seedError = if (input.method == DisorderMethod.RANDOM) seedError(input.seedText) else null
        if (countError != null || seedError != null) return Parsed(null, countError, seedError)
        val request = CandidateRequest(
            method = input.method,
            count = input.countText.trim().toInt(),
            // A seed belongs to random sampling only; enumerate must not receive one.
            seed = if (input.method == DisorderMethod.RANDOM) input.seedText.trim().toLong() else null,
            coupled = input.coupled,
            independentAssemblies = input.independentAssemblies,
        )
        // The backend contract is the last word; its message is shown rather than a crash if the two ever disagree.
        val late = request.validationError()
        return if (late != null) Parsed(null, late, null) else Parsed(request, null, null)
    }

    fun countError(text: String): String? {
        val t = text.trim()
        val range = "1 to ${CandidateLimits.MAX_CANDIDATES}"
        return when {
            t.isEmpty() -> "Enter how many candidates to ask for ($range)."
            !DIGITS.matches(t) -> "Use a whole number from $range."
            (t.toIntOrNull() ?: Int.MAX_VALUE) < 1 -> "Ask for at least 1 candidate."
            (t.toIntOrNull() ?: Int.MAX_VALUE) > CandidateLimits.MAX_CANDIDATES ->
                "At most ${CandidateLimits.MAX_CANDIDATES} candidates can be generated at once."
            else -> null
        }
    }

    fun seedError(text: String): String? {
        val t = text.trim()
        return when {
            t.isEmpty() -> "Random sampling needs an explicit seed (0 to ${CandidateLimits.MAX_SEED})."
            !DIGITS.matches(t) -> "The seed must be a whole number from 0 to ${CandidateLimits.MAX_SEED}."
            (t.toLongOrNull() ?: Long.MAX_VALUE) > CandidateLimits.MAX_SEED ->
                "The seed must not exceed ${CandidateLimits.MAX_SEED} (unsigned 32-bit)."
            else -> null
        }
    }
}

/** What the Operate panel shows and allows for one session state. Recomputed on every state change. */
data class OperateUi(
    val hasStructure: Boolean,
    val canGenerate: Boolean,
    val generating: Boolean,
    /** Honest wording of the cancel button: it stops waiting, it does not stop the solver. */
    val showCancel: Boolean,
    val solverStillRunning: Boolean,
    /** The last generation's failure text, or null. */
    val failure: String?,
    val ensemble: CandidateEnsemble?,
    val rows: List<Row>,
    val sourceChecked: Boolean,
    /** A restored version-1 session: the committed result can be previewed and exported, never created again. */
    val legacyAvailable: Boolean,
    val legacyChecked: Boolean,
    val exportSelectedEnabled: Boolean,
    val exportAllEnabled: Boolean,
    val exportLegacyVisible: Boolean,
    val exportLegacyEnabled: Boolean,
    /** The export whose last write failed, so its button reads "Retry ...". */
    val retry: ExportChoice?,
    val previewLabel: String?,
) {
    data class Row(val id: String, val text: String, val description: String, val checked: Boolean, val duplicate: Boolean)

    companion object {
        fun of(s: SessionController.State): OperateUi {
            val e = s.ensemble
            val dialogOpen = s.exportChoice != null && !s.exportFailed
            val selected = s.selectedCandidateId.takeIf { s.showing == Showing.CANDIDATE }
            return OperateUi(
                hasStructure = s.structure != null,
                canGenerate = s.canGenerate,
                generating = s.generating,
                showCancel = s.generating,
                solverStillRunning = s.solverStillRunning,
                failure = (s.generation as? GenerationStatus.Failed)?.message,
                ensemble = e,
                rows = e?.candidates?.map { c ->
                    val picked = c.id == selected
                    Row(c.id, OperateText.candidateRow(c), OperateText.candidateDescription(c, picked), picked, c.isDuplicate)
                } ?: emptyList(),
                sourceChecked = s.showing == Showing.ORIGINAL,
                legacyAvailable = s.committedStructure != null,
                legacyChecked = s.showing == Showing.LEGACY_COMMIT,
                exportSelectedEnabled = s.canExportSelected && !dialogOpen,
                exportAllEnabled = s.canExportAll && !dialogOpen,
                exportLegacyVisible = s.exportCif != null,
                exportLegacyEnabled = s.canExportLegacy && !dialogOpen,
                retry = s.exportChoice.takeIf { s.exportFailed },
                previewLabel = OperateText.previewLabel(s),
            )
        }
    }
}

/**
 * Decides when the Operate panel should scroll to a result: exactly once per generation that was seen running and
 * then delivered a different ensemble while the Operate layer is visible. A cancelled or failed run, a re-render of
 * the same ensemble, a restored session or a rotation never scrolls, so the user's own scrolling is not overridden.
 * Pure (identity comparison only) so it is unit-tested on the JVM.
 */
class ResultScrollTracker {
    private var pending = false
    private var ensembleAtStart: Any? = null

    /** Call on every rendered state; returns true when the panel should scroll to the new result now. */
    fun onState(generating: Boolean, ensemble: Any?, operateVisible: Boolean): Boolean {
        if (generating) {
            if (!pending) { pending = true; ensembleAtStart = ensemble }
            return false
        }
        if (!pending) return false
        pending = false
        val fresh = ensemble != null && ensemble !== ensembleAtStart
        ensembleAtStart = null
        return fresh && operateVisible
    }
}

object OperateText {
    /** Names what the viewport / Analysis currently show when it is not the source; null for the source itself. */
    fun previewLabel(s: SessionController.State): String? = when (s.showing) {
        Showing.CANDIDATE -> s.selectedCandidateId
        Showing.LEGACY_COMMIT -> if (s.committedStructure != null) "restored committed result" else null
        Showing.ORIGINAL -> null
    }

    fun candidateRow(c: DisorderCandidate): String =
        if (c.duplicateOf != null) "${c.id} · repeats ${c.duplicateOf}" else c.id

    fun candidateDescription(c: DisorderCandidate, selected: Boolean): String = buildString {
        append("Candidate ${c.id}")
        if (c.duplicateOf != null) append(", duplicate of ${c.duplicateOf}")
        append(", ${c.keptIndices.size} atoms")
        append(if (selected) ", previewing now" else ", tap to preview")
    }

    /** One line saying which structure the viewport shows, and that the source was not modified. */
    fun previewStatus(s: SessionController.State): String = when (s.showing) {
        Showing.CANDIDATE -> "Previewing ${s.selectedCandidateId}. The loaded CIF is unchanged."
        Showing.LEGACY_COMMIT -> "Showing the restored committed result (from an earlier version). The loaded CIF is unchanged."
        Showing.ORIGINAL ->
            if (s.ensemble != null) "Showing the structure as loaded. No candidate is selected." else "Showing the structure as loaded."
    }

    /** Request, result counts, seed, options and every warning, in a stable order. */
    fun ensembleLines(e: CandidateEnsemble): List<String> {
        val lines = ArrayList<String>()
        lines += when (e.method) {
            DisorderMethod.ENUMERATE -> "Method: enumerate (up to ${e.requestedCount}; may return fewer)"
            DisorderMethod.RANDOM -> "Method: random (${e.requestedCount} samples; samples may repeat)"
        }
        lines += "Requested ${e.requestedCount} · returned ${e.actualCount} · unique ${e.uniqueCount} · duplicates ${e.duplicateCount}"
        lines += "Seed: ${e.seed ?: "not used"}"
        lines += "Independent assemblies: ${yesNo(e.independentAssemblies)} · Couple symmetry copies: ${yesNo(e.coupled)}"
        if (e.fewerThanRequested) lines += "MolCrysKit returned fewer than requested; none were invented."
        if (e.duplicateCount > 0) lines += "Duplicates are kept and marked; none were removed."
        return lines
    }

    fun warningLines(e: CandidateEnsemble): List<String> = e.warnings.map { w ->
        val tag = listOf(w.source, w.category).filter { it.isNotBlank() }.joinToString(" · ")
        if (tag.isEmpty()) w.message else "[$tag] ${w.message}"
    }

    /** One compact line for the top of the result: counts only. Method, seed, options and notes are in [ensembleLines]. */
    fun resultSummary(e: CandidateEnsemble): String =
        "Returned ${e.actualCount} of ${e.requestedCount} requested · ${e.uniqueCount} unique · ${e.duplicateCount} duplicate" +
            if (e.duplicateCount == 1) "" else "s"

    /** Count line shown right under [resultSummary]; the full text stays in the collapsible warnings below. */
    fun warningNotice(e: CandidateEnsemble): String = when (val n = e.warnings.size) {
        0 -> "No solver warnings reported."
        1 -> "⚠ 1 warning from the solver — expand it below the exports for the full text."
        else -> "⚠ $n warnings from the solver — expand them below the exports for the full text."
    }

    fun limitsLine(): String =
        "Limits: up to ${CandidateLimits.MAX_CANDIDATES} candidates; source CIF up to " +
            "${CandidateLimits.MAX_SOURCE_BYTES / (1024 * 1024)} MiB; result up to ${CandidateLimits.MAX_PAYLOAD_BYTES / (1024 * 1024)} MiB. " +
            "Nothing is truncated: a run over a limit fails."

    private fun yesNo(b: Boolean) = if (b) "yes" else "no"
}
