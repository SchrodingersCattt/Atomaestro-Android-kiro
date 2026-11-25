package dev.mattervis.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The Python side. Implementations must be safe to call from any dispatcher. */
interface CifBackend {
    /** Returns the snapshot JSON of `bridge.analyze`. */
    suspend fun analyze(path: String): String

    /** Returns `{"snapshot": ..., "cif": ...}` JSON of `bridge.commit_major_with_cif`. */
    suspend fun commitMajorWithCif(path: String): String

    /**
     * Returns the JSON of `bridge.generate_candidates` for the CIF at [path] (a schema-1 result, or `{error, code}`).
     * [sourceName] is the user's display name, used only for provenance. The default reports the API as unavailable
     * so older backends keep compiling.
     */
    suspend fun generateCandidates(path: String, sourceName: String?, request: CandidateRequest): String =
        """{"error":"This backend cannot generate disorder candidates","code":"unavailable"}"""
}

/**
 * All load / selection / commit / export state, with no Android dependencies.
 * Must be called from a single (main) thread; background work is hopped through [io] and
 * the backend, and results are applied only if their generation is still current.
 */
class SessionController(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val tempDir: File,
    private val backend: CifBackend,
    /** Optional bounded copy of the session so it can be rebuilt if the OS kills the process. */
    private val store: SessionStore? = null,
) {
    enum class Phase { IDLE, LOADING, READY, COMMITTING }

    data class Message(val text: String, val isError: Boolean)

    data class State(
        val phase: Phase = Phase.IDLE,
        val structure: Structure? = null,
        val sourceName: String? = null,
        /** Independent group choice per disorder assembly; [GroupSelection.ALL] (the default) shows everything. */
        val selection: GroupSelection = GroupSelection.ALL,
        val committed: Boolean = false,
        /** CIF text returned by upstream for the current commit; null until a commit succeeds. */
        val exportCif: String? = null,
        val message: Message? = null,
        /** The user's mode choice; Unit cell is the default and applies only when the cell is valid. */
        val requestedDisplayMode: DisplayMode = DisplayMode.UNIT_CELL,
        /** The visible layer. Kept across loads (and, because the controller lives in a ViewModel, rotation). */
        val layer: Layer = Layer.DISPLAY,
        /** Display preference: draw the a / b / c axis key over the viewport. Kept across loads. */
        val showAxes: Boolean = true,
        /** The analysis snapshot exactly as first loaded; a commit replaces [structure] but never this. */
        val loaded: Structure? = null,
        /** The last commit attempt failed; commit stays available as a retry. */
        val commitFailed: Boolean = false,
        /** The last export write failed; export stays available as a retry. */
        val exportFailed: Boolean = false,
        /**
         * Recovery is enabled but the current session could not be saved (write failure, size cap, no space).
         * The in-memory session is fully usable; [message] carries a persistent warning (and, once committed, a
         * prompt to export). Never set when recovery is disabled.
         */
        val recoveryUnsaved: Boolean = false,
        /**
         * A saved session exists on disk but restoring it failed for a reason that is not proof of damage.
         * The record is kept; [SessionController.retryRestore] or the next launch tries again.
         */
        val canRetryRestore: Boolean = false,
        /**
         * Display name of a newly picked document that is still being loaded as a CANDIDATE. While it is non-null the
         * previous session ([structure], [exportCif], ...) stays fully intact and exportable; it is replaced only when
         * the candidate has loaded completely, and left untouched if the candidate fails or is cancelled.
         */
        val candidateName: String? = null,
        /** Every candidate of the last successful generation, or null. Replaced (never merged) by the next one. */
        val ensemble: CandidateEnsemble? = null,
        /** Generation progress / last error. Independent of [message] and [phase]. */
        val generation: GenerationStatus = GenerationStatus.Idle,
        /**
         * A generation was cancelled or superseded while its solver call was running. The call cannot be interrupted;
         * it keeps using the CPU until it returns and its result is discarded. Cleared when it returns.
         */
        val solverStillRunning: Boolean = false,
        /** What the viewport shows. [structure] is the structure for it. */
        val showing: Showing = Showing.ORIGINAL,
        /** The explicitly selected candidate (null until the user selects one; never defaulted to the first). */
        val selectedCandidateId: String? = null,
        /** The structure of the legacy Commit Major result (committed or restored version-1 session), else null. */
        val committedStructure: Structure? = null,
        /** The export in progress (save dialog open) or the one that last failed and can be retried; else null. */
        val exportChoice: ExportChoice? = null,
        /**
         * Recovery is enabled but [ensemble] could not be saved. It works normally in memory; [message] carries a
         * persistent warning until the whole ensemble is exported as a ZIP.
         */
        val ensembleUnsaved: Boolean = false,
    ) {
        val loadingCandidate get() = candidateName != null
        val busy get() = phase == Phase.LOADING || phase == Phase.COMMITTING || loadingCandidate
        /** The generic "Retry recovery" action is shown only while a kept record can be retried. */
        val showRetryRecovery get() = canRetryRestore

        /** Retrying is disabled while a load/restore/commit is running ([retryRestore] ignores it too). */
        val enableRetryRecovery get() = canRetryRestore && !busy
        val canCommit get() = phase == Phase.READY && structure != null && !committed && !loadingCandidate

        val generating get() = generation is GenerationStatus.Running
        val canGenerate get() = phase == Phase.READY && structure != null && !loadingCandidate && !generating
        val selectedCandidate: DisorderCandidate? get() = selectedCandidateId?.let { ensemble?.candidate(it) }
        val canExportSelected get() = phase == Phase.READY && selectedCandidate != null
        val canExportAll get() = phase == Phase.READY && ensemble != null
        val canExportLegacy get() = phase == Phase.READY && exportCif != null
        val canExport get() = canExportSelected || canExportAll || canExportLegacy

        /** The export choices that could be started now, in a stable order. */
        val availableExports: List<ExportChoice>
            get() = listOfNotNull(
                ExportChoice.SELECTED_CANDIDATE.takeIf { canExportSelected },
                ExportChoice.ALL_CANDIDATES.takeIf { canExportAll },
                ExportChoice.LEGACY_COMMIT.takeIf { canExportLegacy },
            )
        val canSelect get() = structure != null && structure.assemblies.isNotEmpty()

        /** The mode actually shown (As loaded when there is no valid cell). */
        val displayMode: DisplayMode get() = DisplayMode.effective(structure, requestedDisplayMode)

        /** Whether the Unit cell / As loaded choice is offered (a valid nondegenerate cell is present). */
        val canChooseDisplayMode get() = structure?.lattice != null
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Identity of the in-memory session; bumped whenever a session is adopted. Guards commit / export / restore. */
    @Volatile private var generation = 0L
    /** Bumped by every [load] request (and by [cancelLoad]); only the newest candidate may be adopted. */
    @Volatile private var loadSeq = 0L
    @Volatile private var released = false
    private var recordId: String? = null
    /** A valid-looking record on disk has not (yet) been rebuilt by this controller; teardown must not erase it. */
    private var unrecovered = false
    private val storeLock = Mutex()
    private var loadJob: Job? = null
    private var restoreJob: Job? = null
    private var commitJob: Job? = null
    private var restoring = false
    private var currentFile: File? = null
    /** [currentFile] is a cache temp copy (not the store's record), so it is ours to delete when replaced. */
    private var currentIsTemp = false
    private var exportSeq = 0L
    /** The export whose save dialog is open: what it writes was fixed when it began, so later selection cannot change it. */
    private class PendingExport(
        val seq: Long,
        val choice: ExportChoice,
        val ensemble: CandidateEnsemble?,
        val candidate: DisorderCandidate?,
        val base: String,
    )
    private var pendingExport: PendingExport? = null
    @Volatile private var genSeq = 0L
    private var genJob: Job? = null
    /** The [genSeq] whose solver call currently holds the backend (cannot be interrupted once started). */
    private var solverCallSeq = -1L
    private var exportBaseName: String = "structure"
    private val backendLock = Mutex()
    private val cleanup: Job = scope.launch(io) {
        CifInput.purge(tempDir)
        try {
            store?.sweep()
        } catch (e: Exception) {
            // A transient read problem must neither fail the cleanup job (joined by load/restore) nor delete anything.
        }
    }

    init {
        startRestore()
    }

    /** Result of the storage step of adopting a candidate. */
    private sealed interface Adoption {
        /** A newer request superseded this candidate (or the controller was released) before anything was written. */
        object Stale : Adoption
        /** [record] is the new private record; null if recovery is disabled or the write failed ([failed]). */
        class Done(val record: SessionStore.Record?, val failed: Boolean) : Adoption
    }

    /**
     * Starts loading a picked document as a CANDIDATE (transactional replacement). Nothing about the current session
     * is touched until the candidate has been copied, validated, analysed, parsed and (when possible) saved as the
     * new recovery record. If it fails or is superseded or cancelled, the previous structure, source, committed CIF,
     * export ability, recovery record and display / layer / group choices stay exactly as they were and an error is
     * shown. Only the newest request can win; at most one candidate temp copy exists at a time.
     */
    fun load(displayName: String?, open: () -> InputStream?) {
        if (released) return
        val seq = ++loadSeq
        val previous = loadJob
        previous?.cancel()
        val s = _state.value
        val label = displayName ?: "CIF"
        val first = s.structure == null
        _state.value = s.copy(
            candidateName = label,
            // Without any session to keep, behave like a first load (blocking spinner, new name in the title).
            phase = if (first) Phase.LOADING else s.phase,
            sourceName = if (first) displayName else s.sourceName,
        ).say(info("Loading $label…"))

        loadJob = scope.launch {
            var file: File? = null
            try {
                previous?.join() // a superseded candidate that is already being adopted finishes first
                restoreJob?.join() // the record on disk is never replaced underneath a running restore
                if (seq != loadSeq) return@launch
                cleanup.join()
                val created = withContext(io) { CifInput.materialize(open, tempDir, checkCancelled = { ensureActive() }) }
                file = created
                if (seq != loadSeq) return@launch
                val json = backendLock.withLock { backend.analyze(created.absolutePath) }
                if (seq != loadSeq) return@launch
                val structure = SnapshotParser.parse(json)

                // Point of no return: from here the candidate is adopted even if a newer request arrives, so that
                // memory and the on-disk record cannot disagree. The newer request then simply replaces it.
                //
                // The disk write AND the in-memory adoption form ONE non-cancellable transaction. The outer
                // withContext(NonCancellable) stays on the caller's (main) dispatcher; the inner withContext(io) is a
                // child of it, so its dispatcher hop back to main cannot be turned into a CancellationException by a
                // newer pick cancelling this job mid-write. (Splitting them lets the record be replaced on disk while
                // memory still points at the old, now swept, files.)
                withContext(NonCancellable) {
                    val adoption = withContext(io) {
                        storeLock.withLock {
                            if (seq != loadSeq || released) return@withLock Adoption.Stale
                            val st = store ?: return@withLock Adoption.Done(null, failed = false)
                            // saveSource swaps the record atomically (meta.json is renamed last); on any failure the
                            // previous record is left exactly as it was.
                            val rec = try { st.saveSource(created, displayName) } catch (e: Exception) { null }
                            Adoption.Done(rec, failed = rec == null)
                        }
                    }
                    if (adoption !is Adoption.Done) return@withContext
                    if (released) {
                        // Released while writing: nothing may stay behind and nothing is adopted.
                        store?.clear()
                        return@withContext
                    }

                    val oldFile = currentFile
                    val oldWasTemp = currentIsTemp
                    val rec = adoption.record
                    if (rec != null) {
                        recordId = rec.id
                        currentFile = rec.sourceFile
                        currentIsTemp = false
                        file = null // the store consumed the temp copy
                    } else {
                        // The old record (if any) is deliberately left on disk: it is the only recoverable copy.
                        recordId = null
                        currentFile = created
                        currentIsTemp = true
                        file = null // ownership moved to currentFile
                    }
                    if (oldWasTemp && oldFile != null && oldFile != currentFile) scope.launch(io) { oldFile.delete() }
                    unrecovered = false
                    // A generation of the session being replaced must neither be adopted nor saved. Its solver call (if
                    // already running) cannot be interrupted, so that fact is carried into the new session's state.
                    val solverBusy = _state.value.solverStillRunning || (_state.value.generating && solverCallSeq == genSeq)
                    genSeq++
                    genJob?.cancel()
                    generation++
                    exportSeq++
                    pendingExport = null
                    exportBaseName = baseNameOf(displayName)
                    val cur = _state.value
                    _state.value = State(
                        phase = Phase.READY,
                        structure = structure,
                        loaded = structure,
                        sourceName = displayName,
                        layer = cur.layer,
                        showAxes = cur.showAxes,
                        recoveryUnsaved = adoption.failed,
                        solverStillRunning = solverBusy,
                        candidateName = if (seq == loadSeq) null else cur.candidateName,
                    ).say(info("Loaded ${structure.sites.size} sites."))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (seq == loadSeq) failCandidate(describe("Could not load ${displayName ?: "CIF"}", e))
            } finally {
                file?.let { f -> scope.launch(io) { f.delete() } }
            }
        }
    }

    /**
     * Abandons a candidate that is still loading (before it is adopted). The previous session, if any, is untouched.
     * Too late once the candidate has been copied into the recovery record and is being adopted.
     */
    fun cancelLoad() {
        val s = _state.value
        val name = s.candidateName ?: return
        loadSeq++
        loadJob?.cancel()
        val note = info("Cancelled loading $name.")
        _state.value = when {
            s.structure != null || restoring -> s.copy(candidateName = null).say(note)
            else -> State(
                phase = Phase.IDLE, message = note, layer = s.layer, showAxes = s.showAxes, canRetryRestore = s.canRetryRestore,
            )
        }
    }

    /** The candidate failed: keep the previous session if there is one, otherwise show a clean error. */
    private fun failCandidate(text: String) {
        val s = _state.value
        if (s.structure != null || restoring) {
            val keep = s.sourceName?.let { " Still showing $it." }.orEmpty()
            _state.value = s.copy(candidateName = null).say(error(text + if (s.structure != null) keep else ""))
        } else {
            failLoad(text, canRetryRestore = s.canRetryRestore, candidate = null)
        }
    }

    /** Shows another layer. Navigation only: no analysis, no commit, no change to the snapshot or export. */
    fun selectLayer(layer: Layer) {
        val s = _state.value
        if (s.layer != layer) _state.value = s.copy(layer = layer)
    }

    /** Display preference for the axis key overlay. View only. */
    fun setShowAxes(show: Boolean) {
        val s = _state.value
        if (s.showAxes != show) _state.value = s.copy(showAxes = show)
    }

    /**
     * Chooses Unit cell or As loaded. Display only: the structure, commit state and exported CIF are untouched,
     * and no analysis is rerun. Ignored when there is no structure.
     */
    fun setDisplayMode(mode: DisplayMode) {
        val s = _state.value
        if (s.structure == null || s.requestedDisplayMode == mode) return
        _state.value = s.copy(requestedDisplayMode = mode)
    }

    /**
     * Local visibility change for ONE assembly: show only [group] of [assembly] (null = that assembly shows all its
     * groups again). Other assemblies keep their own choice. Unknown assemblies or groups are ignored. Never calls
     * the backend and never changes the structure.
     */
    fun select(assembly: String, group: String?) {
        val s = _state.value
        val structure = s.structure ?: return
        val key = Assembly.normalize(assembly)
        val known = structure.assemblies.firstOrNull { it.key == key } ?: return
        if (group != null && group !in known.groups) return
        val next = s.selection.with(key, group)
        if (next == s.selection) return
        _state.value = s.copy(selection = next).say(null)
    }

    /** Local: every assembly shows all its groups again. */
    fun showAllGroups() {
        val s = _state.value
        if (s.structure == null || s.selection.isShowAll) return
        _state.value = s.copy(selection = GroupSelection.ALL).say(null)
    }

    /** Commits the major disorder component and stores the CIF text that upstream returns. */
    fun commit() {
        val s = _state.value
        val file = currentFile
        if (!s.canCommit || file == null) {
            _state.value = s.say(error(if (s.structure == null) "No CIF file loaded" else "Nothing to commit"))
            return
        }
        val gen = generation
        val id = recordId
        _state.value = s.copy(phase = Phase.COMMITTING, commitFailed = false, message = info("Committing major disorder component…"))
        commitJob = scope.launch {
            try {
                val json = backendLock.withLock { backend.commitMajorWithCif(file.absolutePath) }
                if (gen != generation) return@launch
                val result = SnapshotParser.parseCommit(json)
                val persisted = persistCommit(gen, id, json)
                if (gen != generation) return@launch
                exportSeq++
                pendingExport = null
                val cur = _state.value
                val keep = cur.selection.retainedFor(result.structure)
                _state.value = cur.copy(
                    phase = Phase.READY,
                    structure = result.structure,
                    selection = keep,
                    committed = true,
                    exportCif = result.cif,
                    committedStructure = result.structure,
                    showing = Showing.LEGACY_COMMIT,
                    selectedCandidateId = null,
                    recoveryUnsaved = cur.recoveryUnsaved || !persisted,
                ).say(info("Committed major component (revision ${result.structure.revision}). Ready to export."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) {
                    // Keep the loaded structure; it still matches the loaded file. No export is offered.
                    _state.value = _state.value.copy(
                        phase = Phase.READY, committed = false, exportCif = null, commitFailed = true,
                    ).say(error(describe("Commit failed", e)))
                }
            }
        }
    }

    /**
     * Starts an export and returns the suggested file name for the save dialog (or null, with an error message, if
     * there is nothing to export). What will be written is fixed NOW, so selecting another candidate while the dialog
     * is open cannot change it; replacing the ensemble or the session makes the pending export stale instead.
     *
     * [choice] null means the legacy default: the selected candidate if one is selected, otherwise the committed
     * version-1 result. A ZIP of all candidates is never implied; ask for [ExportChoice.ALL_CANDIDATES] explicitly.
     * Use [ExportChoice.mimeType] for the picker.
     */
    fun beginExport(choice: ExportChoice? = null): String? {
        val s = _state.value
        val chosen = choice ?: when {
            s.canExportSelected -> ExportChoice.SELECTED_CANDIDATE
            s.canExportLegacy -> ExportChoice.LEGACY_COMMIT
            else -> null
        }
        if (chosen == null || chosen !in s.availableExports) {
            val why = when (chosen) {
                ExportChoice.SELECTED_CANDIDATE -> "Nothing to export. Select a candidate first."
                ExportChoice.ALL_CANDIDATES -> "Nothing to export. Generate candidates first."
                else -> if (s.ensemble != null) "Nothing to export. Select a candidate or export all candidates."
                else "Nothing to export. Generate candidates first."
            }
            _state.value = s.say(error(why))
            return null
        }
        val ensemble = s.ensemble
        val candidate = s.selectedCandidate
        pendingExport = PendingExport(exportSeq, chosen, ensemble.takeIf { chosen != ExportChoice.LEGACY_COMMIT }, candidate.takeIf { chosen == ExportChoice.SELECTED_CANDIDATE }, exportBaseName)
        _state.value = s.copy(exportFailed = false, exportChoice = chosen)
        return when (chosen) {
            ExportChoice.SELECTED_CANDIDATE -> ExportNames.candidateFile(ExportNames.safeBase(exportBaseName), candidate!!.id)
            ExportChoice.ALL_CANDIDATES -> ExportNames.archiveFile(ExportNames.safeBase(exportBaseName))
            ExportChoice.LEGACY_COMMIT -> "${ExportNames.safeBase(exportBaseName)}-major.cif"
        }
    }

    /** The user dismissed the save dialog. */
    fun cancelExport() {
        pendingExport = null
        val s = _state.value
        if (s.exportChoice != null && !s.exportFailed) _state.value = s.copy(exportChoice = null)
    }

    /**
     * Writes the export begun by [beginExport] to the destination the user chose. A single CIF is written in one go;
     * the ZIP is streamed entry by entry (see [CandidateZip]). If the export became stale (another CIF was loaded, or
     * the candidates were regenerated, since Save was requested), the destination is never opened.
     *
     * The destination is never deleted or otherwise removed, whether the export is stale or the
     * write fails: the user may have picked a pre-existing document in the save dialog.
     */
    fun finishExport(open: () -> OutputStream?) {
        val pending = pendingExport
        pendingExport = null
        val s = _state.value
        val fresh = pending != null && pending.seq == exportSeq && when (pending.choice) {
            ExportChoice.LEGACY_COMMIT -> s.exportCif != null
            else -> pending.ensemble != null && s.ensemble === pending.ensemble
        }
        if (pending == null || !fresh) {
            _state.value = s.copy(exportChoice = null).say(
                error("Export cancelled: the structure changed since Save was requested. The destination was left untouched.")
            )
            return
        }
        val legacyText = s.exportCif
        val gen = generation
        val seq = pending.seq
        scope.launch {
            try {
                withContext(io) {
                    val out = open() ?: throw IOException("Could not open the destination")
                    out.use {
                        when (pending.choice) {
                            ExportChoice.LEGACY_COMMIT -> it.write(legacyText!!.toByteArray(Charsets.UTF_8))
                            ExportChoice.SELECTED_CANDIDATE -> it.write(pending.candidate!!.cif.toByteArray(Charsets.UTF_8))
                            ExportChoice.ALL_CANDIDATES -> CandidateZip.write(pending.ensemble!!, ExportNames.safeBase(pending.base), it)
                        }
                    }
                }
                if (gen == generation && seq == exportSeq) {
                    val cur = _state.value
                    val done = when (pending.choice) {
                        // The committed CIF is now in a file the user chose, so a lost recovery copy of the commit no
                        // longer endangers it. (The loaded source is still the user's own file.)
                        ExportChoice.LEGACY_COMMIT -> cur.copy(exportFailed = false, exportChoice = null, recoveryUnsaved = false)
                            .say(info("CIF exported."))
                        ExportChoice.SELECTED_CANDIDATE -> cur.copy(exportFailed = false, exportChoice = null)
                            .say(info("Exported ${pending.candidate!!.id}."))
                        // Every candidate is in a file the user chose, so an unsaved recovery copy no longer matters.
                        ExportChoice.ALL_CANDIDATES -> cur.copy(
                            exportFailed = false, exportChoice = null,
                            ensembleUnsaved = cur.ensembleUnsaved && cur.ensemble !== pending.ensemble,
                        ).say(info("Exported a ZIP of ${pending.ensemble!!.actualCount} candidates with provenance."))
                    }
                    _state.value = done
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) {
                    _state.value = _state.value.copy(exportFailed = true, exportChoice = pending.choice)
                        .say(error(describe("Export failed", e)))
                }
            }
        }
    }

    // ---- Operate: ordered disorder candidates ------------------------------------------------------------------

    /**
     * Generates ordered structures from the current source with MolCrysKit `enumerate` / `random` (through
     * `mat_viewer.phone.generate_disorder_candidates`), off the main thread. ALL candidates are kept and nothing is
     * selected: the viewport, [State.structure], the loaded source and the source file are unchanged until the user
     * calls [selectCandidate]. The legacy optimal/major path is never used.
     *
     * Invalid requests, a missing CIF, a source above [CandidateLimits.MAX_SOURCE_BYTES] and a run already in
     * progress are refused without calling Python. A failure leaves any earlier ensemble in place. The result is
     * adopted only if the session and this request are still current when it arrives.
     */
    fun generateCandidates(request: CandidateRequest) {
        if (released) return
        val s = _state.value
        request.validationError()?.let { return failGeneration(s, request, CandidateErrorCode.INVALID_REQUEST, it) }
        if (s.generating) {
            _state.value = s.say(error("Candidates are already being generated. Cancel that run first."))
            return
        }
        val file = currentFile
        if (!s.canGenerate || file == null) {
            _state.value = s.say(error(if (s.structure == null) "No CIF file loaded" else "Wait for the current operation to finish."))
            return
        }
        val size = file.length()
        if (size > CandidateLimits.MAX_SOURCE_BYTES) {
            return failGeneration(
                s, request, CandidateErrorCode.LIMIT,
                "This CIF is ${size / 1024} KiB as plain text; candidate generation is limited to ${CandidateLimits.MAX_SOURCE_BYTES / (1024 * 1024)} MiB sources on this phone. Nothing was generated.",
            )
        }
        val gen = generation
        val seq = ++genSeq
        val id = recordId
        val name = s.sourceName
        _state.value = s.copy(generation = GenerationStatus.Running(request))
            .say(info("Generating up to ${request.count} ${request.method.wire} candidates…"))

        genJob = scope.launch {
            try {
                val json = backendLock.withLock {
                    solverCallSeq = seq
                    backend.generateCandidates(file.absolutePath, name, request)
                }
                if (gen != generation || seq != genSeq || released) return@launch
                val ensemble = withContext(io) {
                    CandidateEnsembleParser.parse(json, request, listOfNotNull(file.absolutePath, file.parent))
                }
                if (gen != generation || seq != genSeq || released) return@launch

                // Save and adopt as one non-cancellable step (as in load): a cancel racing the write must not leave a
                // saved ensemble that memory does not have. If it did lose the race, the saved copy is withdrawn.
                withContext(NonCancellable) {
                    val saved = withContext(io) {
                        storeLock.withLock {
                            if (gen != generation || seq != genSeq || released) return@withLock Saved.Skipped
                            val st = store ?: return@withLock Saved.Ok(null)
                            if (id == null) return@withLock Saved.Failed // the source itself was never saved
                            val written = try { st.saveEnsemble(id, json) } catch (e: Exception) { null }
                            if (released) st.clear()
                            if (written == null) Saved.Failed else Saved.Ok(written)
                        }
                    }
                    if (saved is Saved.Skipped) return@withContext
                    if (gen != generation || seq != genSeq || released) {
                        if (saved is Saved.Ok && saved.name != null && id != null) {
                            withContext(io) { storeLock.withLock { store?.discardEnsemble(id, saved.name) } }
                        }
                        return@withContext
                    }
                    exportSeq++
                    pendingExport = null
                    var cur = _state.value
                    val replaced = cur.ensemble != null
                    if (cur.showing == Showing.CANDIDATE) cur = cur.showOriginal() // its candidate belongs to the old ensemble
                    _state.value = cur.copy(
                        ensemble = ensemble,
                        selectedCandidateId = null,
                        generation = GenerationStatus.Idle,
                        exportChoice = null,
                        exportFailed = false,
                        ensembleUnsaved = saved is Saved.Failed && store != null,
                    ).say(info(summary(ensemble) + if (replaced) " They replace the previous candidates." else ""))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation && seq == genSeq) {
                    val code = (e as? CandidateException)?.code ?: CandidateErrorCode.FAILED
                    val text = (e as? CandidateException)?.message ?: describe("Candidate generation failed", e)
                    failGeneration(_state.value, request, code, text)
                }
            } finally {
                if (solverCallSeq == seq) {
                    solverCallSeq = -1
                    if (_state.value.solverStillRunning && seq != genSeq) _state.value = _state.value.copy(solverStillRunning = false)
                }
            }
        }
    }

    /**
     * Stops waiting for the running generation. Its result will be discarded, never adopted and never saved. This is
     * honest about what it cannot do: a solver call that has already started cannot be interrupted, so
     * [State.solverStillRunning] stays true until it returns, and a new generation waits behind it.
     */
    fun cancelGeneration() {
        val s = _state.value
        if (!s.generating) return
        val running = solverCallSeq == genSeq
        genSeq++
        genJob?.cancel()
        _state.value = s.copy(generation = GenerationStatus.Idle, solverStillRunning = running).say(
            info(
                if (running) "Cancelled. The solver cannot be interrupted and may keep running for a while; its result will be discarded."
                else "Cancelled. Nothing was generated."
            ),
        )
    }

    /** Dismisses a generation error (state only). */
    fun clearGenerationError() {
        val s = _state.value
        if (s.generation is GenerationStatus.Failed) _state.value = s.copy(generation = GenerationStatus.Idle)
    }

    /**
     * Previews candidate [id] of the current ensemble in the viewport. The selection is explicit (never defaulted),
     * local, and changes neither the loaded source, the ensemble, nor any export already begun. Unknown ids and
     * unreadable snapshots are refused with an error and leave everything as it was.
     */
    fun selectCandidate(id: String) {
        val s = _state.value
        val candidate = s.ensemble?.candidate(id)
        if (candidate == null) {
            _state.value = s.say(error("No such candidate: $id"))
            return
        }
        val structure = try {
            SnapshotParser.parse(candidate.snapshotJson)
        } catch (e: Exception) {
            _state.value = s.say(error(describe("Could not show $id", e)))
            return
        }
        _state.value = s.copy(
            structure = structure,
            selection = s.selection.retainedFor(structure),
            selectedCandidateId = id,
            showing = Showing.CANDIDATE,
        ).say(info("Showing $id."))
    }

    /** Switches the viewport back to the structure as loaded. The ensemble and its selection list are kept. */
    fun selectOriginal() {
        val s = _state.value
        if (s.structure == null || s.showing == Showing.ORIGINAL) return
        _state.value = s.showOriginal().say(info("Showing the structure as loaded."))
    }

    /** Switches the viewport to the legacy committed result (only present for a committed or restored v1 session). */
    fun selectCommitted() {
        val s = _state.value
        val committed = s.committedStructure ?: return
        if (s.showing == Showing.LEGACY_COMMIT) return
        _state.value = s.copy(
            structure = committed, selection = s.selection.retainedFor(committed), selectedCandidateId = null,
            showing = Showing.LEGACY_COMMIT,
        ).say(null)
    }

    private sealed interface Saved {
        object Skipped : Saved
        object Failed : Saved
        class Ok(val name: String?) : Saved
    }

    private fun State.showOriginal(): State {
        val original = loaded ?: structure
        return copy(
            structure = original,
            selection = if (original != null) selection.retainedFor(original) else selection,
            selectedCandidateId = null,
            showing = Showing.ORIGINAL,
        )
    }

    private fun failGeneration(s: State, request: CandidateRequest, code: CandidateErrorCode, text: String) {
        _state.value = s.copy(generation = GenerationStatus.Failed(request, code, text)).say(error(text))
    }

    private fun summary(e: CandidateEnsemble): String {
        val dup = e.duplicateCount
        return buildString {
            append("Generated ${e.actualCount} of ${e.requestedCount} requested candidates (${e.uniqueCount} unique")
            if (dup > 0) append(", $dup repeated")
            append(").")
            if (e.fewerThanRequested) append(" MolCrysKit returned fewer than requested; none were invented.")
            append(" Select one to preview it, or export them all.")
        }
    }

    /** Reports a UI-level problem (e.g. no picker available) without touching other state. */
    fun reportError(text: String) {
        _state.value = _state.value.say(error(text))
    }

    /**
     * Deletes the current temp file; call when the owner is permanently going away. The persisted record is
     * cleared as a deliberate exit, EXCEPT while it is still unrecovered (restore in flight, failed or awaiting
     * retry): the user never saw that session, so leaving after a restore error must not destroy it.
     */
    fun release() {
        released = true
        loadJob?.cancel()
        restoreJob?.cancel()
        commitJob?.cancel()
        genJob?.cancel()
        currentFile?.delete() // synchronous: the scope may already be cancelled
        currentFile = null
        recordId = null
        if (!unrecovered) store?.clear() // a deliberate exit must not leave the user's document behind
    }

    /** Tries again to rebuild the saved session after a restore failure that was not proof of damage. */
    fun retryRestore() {
        val s = _state.value
        if (store == null || !s.canRetryRestore || s.busy || released) return
        startRestore()
    }

    /**
     * Rebuilds the last session after the process was killed and restarted. Only the persisted source CIF
     * (and, if a commit had succeeded, the commit result) are read; the structure is re-derived by running the
     * normal analysis again, so what is shown always comes from the same code path as a fresh load. Any newer
     * load (a different generation) wins.
     *
     * What happens to the record on failure:
     *  - demonstrably invalid (malformed/inconsistent record, or the CIF validator says "Invalid CIF"): removed;
     *  - anything else (Python start-up or memory pressure, I/O error, an unclassified analysis error): KEPT,
     *    an error with a retry is shown, and the next launch tries again;
     *  - the user choosing another document ([load]) replaces it.
     */
    private fun startRestore() {
        val store = store ?: return
        val gen = generation
        unrecovered = true // until proven otherwise: a record may exist and must survive teardown
        restoring = true
        restoreJob = scope.launch {
            try {
                cleanup.join()
                val restored = withContext(io) { storeLock.withLock { store.read() } }
                if (restored == null) {
                    if (gen == generation) {
                        unrecovered = false // nothing (valid) on disk
                        val cur = _state.value
                        if (cur.structure == null && cur.candidateName == null && cur.phase == Phase.LOADING) {
                            _state.value = cur.copy(phase = Phase.IDLE)
                        }
                    }
                    return@launch
                }
                if (gen != generation || released) return@launch
                val record = restored.record
                exportBaseName = baseNameOf(record.sourceName)
                _state.value = _state.value.copy(
                    phase = Phase.LOADING, sourceName = record.sourceName, canRetryRestore = false,
                ).say(info("Restoring ${record.sourceName ?: "CIF"}…"))
                val json = backendLock.withLock { backend.analyze(record.sourceFile.absolutePath) }
                if (gen != generation) return@launch
                val loaded = SnapshotParser.parse(json)
                var commit: SnapshotParser.CommitResult? = null
                var commitLost = restored.commitLost
                if (restored.commitJson != null) {
                    commit = try {
                        SnapshotParser.parseCommit(restored.commitJson)
                    } catch (e: SnapshotException) {
                        // Syntactically unusable payload: demonstrably invalid, the source is kept.
                        commitLost = true
                        withContext(io) { storeLock.withLock { if (gen == generation) store.discardCommit(record.id) } }
                        null
                    }
                }
                if (gen != generation) return@launch
                // The candidate ensemble (if any) must belong to exactly this source: its recorded SHA-256 has to match
                // the restored file. Anything else is dropped with a message, never shown as if it were current.
                var ensemble: CandidateEnsemble? = null
                var ensembleLost = restored.ensembleLost
                if (restored.ensembleJson != null) {
                    ensemble = try {
                        withContext(io) {
                            val parsed = CandidateEnsembleParser.parse(restored.ensembleJson)
                            if (parsed.source.sha256 != sha256(record.sourceFile)) {
                                throw CandidateException(CandidateErrorCode.FAILED, "saved candidates do not belong to the saved CIF")
                            }
                            parsed
                        }
                    } catch (e: CandidateException) {
                        ensembleLost = true
                        withContext(io) { storeLock.withLock { if (gen == generation) store.discardEnsemble(record.id, null) } }
                        null
                    }
                }
                if (gen != generation) return@launch
                recordId = record.id
                currentFile = record.sourceFile
                unrecovered = false
                exportSeq++
                pendingExport = null
                val name = record.sourceName ?: "CIF"
                val base = when {
                    commit != null -> info("Restored $name and its committed result after the app was restarted. Ready to export.")
                    commitLost -> error("Restored $name after the app was restarted, but its saved commit result was damaged and could not be restored. Commit again to export.")
                    else -> info("Restored $name after the app was restarted.")
                }
                val note = when {
                    ensembleLost -> error("${base.text} Its saved generated candidates were damaged or did not match and could not be restored; generate them again.")
                    ensemble != null -> Message("${base.text} Restored ${ensemble.actualCount} generated candidates; select one to preview it.", base.isError)
                    else -> base
                }
                _state.value = _state.value.copy(
                    phase = Phase.READY,
                    sourceName = record.sourceName,
                    structure = commit?.structure ?: loaded,
                    loaded = loaded,
                    selection = GroupSelection.ALL,
                    committed = commit != null,
                    exportCif = commit?.cif,
                    committedStructure = commit?.structure,
                    showing = if (commit != null) Showing.LEGACY_COMMIT else Showing.ORIGINAL,
                    ensemble = ensemble,
                    selectedCandidateId = null,
                    generation = GenerationStatus.Idle,
                    exportChoice = null,
                    ensembleUnsaved = false,
                    recoveryUnsaved = false,
                    canRetryRestore = false,
                ).say(note)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) {
                    if (isDemonstrablyInvalid(e)) {
                        unrecovered = false
                        forgetRecord(gen)
                        failLoad(describe("Could not restore the previous CIF; it was invalid and has been discarded", e))
                    } else {
                        // Possibly transient: keep the record (and its unexported commit) for a retry or the next launch.
                        failLoad(
                            describe("Could not restore the previous CIF. It is still saved: retry, or reopen the app to try again", e),
                            canRetryRestore = true,
                        )
                    }
                }
            } finally {
                restoring = false
            }
        }
    }

    /** Only the CIF validator's own verdict proves the saved file bad; every other failure may be environmental. */
    private fun isDemonstrablyInvalid(e: Exception): Boolean =
        e is SnapshotException && e.message?.startsWith("Invalid CIF:") == true

    /** Removes the persisted record unless a newer generation has taken over. */
    private suspend fun forgetRecord(gen: Long) {
        val store = store ?: return
        withContext(io) { storeLock.withLock { if (gen == generation) store.clear() } }
    }

    /**
     * Saves the commit result with its record, before the UI offers export. Returns false only when recovery is
     * enabled, the work is current, and the commit could not be saved (no record, size cap, write failure).
     */
    private suspend fun persistCommit(gen: Long, id: String?, json: String): Boolean {
        val store = store ?: return true
        return withContext(io) {
            storeLock.withLock {
                if (gen != generation || released) return@withLock true
                if (id == null) return@withLock false // the source itself was never saved
                val ok = try { store.saveCommit(id, json) } catch (e: Exception) { false }
                if (released) store.clear()
                ok
            }
        }
    }

    /** No session to keep: a clean error state. A candidate still waiting (e.g. behind a restore) stays pending. */
    private fun failLoad(text: String, canRetryRestore: Boolean = false, candidate: String? = _state.value.candidateName) {
        _state.value = State(
            phase = if (candidate != null) Phase.LOADING else Phase.IDLE, message = error(text),
            sourceName = candidate, layer = _state.value.layer, showAxes = _state.value.showAxes,
            canRetryRestore = canRetryRestore, candidateName = candidate,
        )
    }

    /**
     * Sets [m] as the message. While a session is not recoverable, the warning is part of every message (and is
     * the message when [m] is null), so it cannot be cleared by later activity; this is what makes it visible.
     */
    private fun State.say(m: Message?): State {
        val loading = candidateName
        val sessionWarning = if (recoveryUnsaved) {
            if (committed && exportCif != null) {
                "The committed result could not be saved for recovery and would be lost if the app is closed or killed. Export the CIF now."
            } else {
                "This session could not be saved for recovery; if the system closes the app you will need to reopen the CIF."
            }
        } else null
        val ensembleWarning = if (ensembleUnsaved && ensemble != null) {
            "The generated candidates could not be saved for recovery and would be lost if the app is closed or killed. Export all candidates (ZIP) now."
        } else null
        val warning = listOfNotNull(sessionWarning, ensembleWarning).joinToString(" ").ifEmpty { null }
        val merged = when {
            warning == null && m == null && loading != null -> Message("Loading $loading…", false)
            warning == null -> m
            m == null && loading != null -> Message("Loading $loading… $warning", true)
            m == null -> Message(warning, true)
            else -> Message("${m.text} $warning", true)
        }
        return copy(message = merged)
    }

    private fun describe(prefix: String, e: Exception): String =
        "$prefix: ${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}"

    private fun info(t: String) = Message(t, false)
    private fun error(t: String) = Message(t, true)

    private fun baseNameOf(displayName: String?): String = ExportNames.safeBase(displayName)
}
