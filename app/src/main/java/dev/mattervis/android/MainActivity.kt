package dev.mattervis.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import com.google.android.material.textfield.TextInputLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

/**
 * Three-layer front end over one persistent GPU viewport: Display (view only), Operate (generate, preview and export
 * ordered disorder candidates) and Analysis (read-only facts of whatever is shown). The selected layer lives in the
 * session state, which survives configuration changes.
 * Open CIF is a global action in the header. This class only wires views to [SessionController]; the Display and
 * Analysis layers never reach the Python backend.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var controller: SessionController
    private lateinit var atomView: AtomView
    private lateinit var messageView: TextView
    private lateinit var openCifButton: Button
    private lateinit var operateProgress: View
    private lateinit var retryRecoveryButton: Button

    // Operate layer views.
    private lateinit var enumerateButton: MaterialButton
    private lateinit var randomButton: MaterialButton
    private lateinit var modeExplanation: TextView
    private lateinit var countLayout: TextInputLayout
    private lateinit var countInput: EditText
    private lateinit var seedLayout: TextInputLayout
    private lateinit var seedInput: EditText
    private lateinit var advancedToggle: MaterialButton
    private lateinit var advancedBody: View
    private lateinit var independentCheck: CheckBox
    private lateinit var coupledCheck: CheckBox
    private lateinit var generateButton: MaterialButton
    private lateinit var cancelGenerationButton: MaterialButton
    private lateinit var solverNote: TextView
    private lateinit var generationError: TextView
    private lateinit var resultSection: View
    private lateinit var resultSummary: TextView
    private lateinit var resultDetails: View
    private lateinit var warningsToggle: MaterialButton
    private lateinit var warningsText: TextView
    private lateinit var runDetailsToggle: MaterialButton
    private lateinit var runDetailsText: TextView
    private lateinit var controlsScroll: android.widget.ScrollView
    private var warningsExpanded = false
    private var runDetailsExpanded = false
    private var warningCount = 0
    private val resultScroll = ResultScrollTracker()
    private lateinit var previewStatus: TextView
    private lateinit var candidateContainer: LinearLayout
    private lateinit var exportSelectedButton: MaterialButton
    private lateinit var exportAllButton: MaterialButton
    private lateinit var exportLegacyButton: MaterialButton
    private var method = DisorderMethod.ENUMERATE
    private var advancedExpanded = false

    /** Last candidate-list configuration rendered, so tapping does not rebuild rows needlessly. */
    private var renderedRows: List<Any?>? = null

    private lateinit var layerDisplayButton: MaterialButton
    private lateinit var layerOperateButton: MaterialButton
    private lateinit var layerAnalysisButton: MaterialButton
    private lateinit var displayPanel: View
    private lateinit var operatePanel: View
    private lateinit var analysisPanel: View
    private lateinit var analysisEmpty: View
    private lateinit var analysisContent: LinearLayout

    private lateinit var groupContainer: LinearLayout
    private lateinit var groupSection: View
    private lateinit var appearanceToggle: MaterialButton
    private lateinit var appearanceBody: View
    private var appearanceExpanded = false
    private lateinit var displaySection: View
    private lateinit var unitCellButton: MaterialButton
    private lateinit var asLoadedButton: MaterialButton
    private lateinit var axesButton: MaterialButton
    private lateinit var axisView: AxisTripodView
    private lateinit var emptyState: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptyHint: TextView
    private lateinit var emptyOpenButton: Button
    private lateinit var tryExampleButton: Button
    private lateinit var exampleNote: View
    private lateinit var loadingState: View
    private lateinit var defaultMessageColors: ColorStateList

    /** Last group-button configuration rendered, to avoid rebuilding the row on every state change. */
    private var renderedGroups: Pair<List<Assembly>, GroupSelection>? = null

    /** Last analysis snapshot rendered; the panel is rebuilt only when the snapshot (or its status) changes. */
    private var renderedAnalysis: List<Any?>? = null

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) loadCif(uri)
    }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) {
            controller.cancelExport()
        } else {
            // The chosen document may pre-exist: it is only ever written to, never deleted.
            controller.finishExport(open = { contentResolver.openOutputStream(uri, "wt") })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true // dark status bar icons on the light slate shell
            isAppearanceLightNavigationBars = true
        }
        setContentView(R.layout.activity_main)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val session = ViewModelProvider(this)[SessionViewModel::class.java]
        controller = session.controller

        atomView = findViewById(R.id.atomView)
        atomView.pendingCamera = session.pendingCamera
        session.pendingCamera = null
        messageView = findViewById(R.id.errorTextView)
        openCifButton = findViewById(R.id.openCifButton)
        groupContainer = findViewById(R.id.groupContainer)
        groupSection = findViewById(R.id.groupSection)
        appearanceToggle = findViewById(R.id.appearanceToggle)
        appearanceBody = findViewById(R.id.appearanceBody)
        appearanceExpanded = savedInstanceState?.getBoolean(STATE_APPEARANCE_EXPANDED) ?: false
        applyAppearanceExpanded()
        appearanceToggle.setOnClickListener { appearanceExpanded = !appearanceExpanded; applyAppearanceExpanded() }
        axisView = findViewById(R.id.axisView)
        emptyState = findViewById(R.id.emptyState)
        emptyTitle = findViewById(R.id.emptyTitle)
        emptyHint = findViewById(R.id.emptyHint)
        emptyOpenButton = findViewById(R.id.emptyOpenButton)
        tryExampleButton = findViewById(R.id.tryExampleButton)
        exampleNote = findViewById(R.id.exampleNote)
        loadingState = findViewById(R.id.loadingState)
        displaySection = findViewById(R.id.displaySection)
        unitCellButton = findViewById(R.id.unitCellModeButton)
        asLoadedButton = findViewById(R.id.asLoadedModeButton)
        axesButton = findViewById(R.id.axesToggleButton)
        layerDisplayButton = findViewById(R.id.layerDisplayButton)
        layerOperateButton = findViewById(R.id.layerOperateButton)
        layerAnalysisButton = findViewById(R.id.layerAnalysisButton)
        displayPanel = findViewById(R.id.displayPanel)
        operatePanel = findViewById(R.id.operatePanel)
        analysisPanel = findViewById(R.id.analysisPanel)
        analysisEmpty = findViewById(R.id.analysisEmpty)
        analysisContent = findViewById(R.id.analysisContent)
        defaultMessageColors = messageView.textColors

        // Navigation only. A checkable button toggles itself on click; render() restores the checked state from the session.
        layerDisplayButton.setOnClickListener { controller.selectLayer(Layer.DISPLAY); renderLayers(controller.state.value) }
        layerOperateButton.setOnClickListener { controller.selectLayer(Layer.OPERATE); renderLayers(controller.state.value) }
        layerAnalysisButton.setOnClickListener { controller.selectLayer(Layer.ANALYSIS); renderLayers(controller.state.value) }

        // Display layer: view-only controls.
        unitCellButton.setOnClickListener { controller.setDisplayMode(DisplayMode.UNIT_CELL); renderDisplayControls(controller.state.value) }
        asLoadedButton.setOnClickListener { controller.setDisplayMode(DisplayMode.AS_LOADED); renderDisplayControls(controller.state.value) }
        axesButton.setOnClickListener { controller.setShowAxes(!controller.state.value.showAxes); renderDisplayControls(controller.state.value) }
        findViewById<View>(R.id.resetViewButton).setOnClickListener { atomView.resetView() }
        findViewById<View>(R.id.fitViewButton).setOnClickListener { atomView.fitView() }

        axisView.bind(atomView)
        atomView.onViewChanged = { axisView.invalidate() }
        atomView.onRenderFailure = { controller.reportError(getString(R.string.gpu_unavailable, it)) }

        // Global file action.
        openCifButton.setOnClickListener { openCifFile() }
        emptyOpenButton.setOnClickListener { openCifFile() }
        // Same controller path as a picked file; a missing asset surfaces as the usual load error.
        tryExampleButton.setOnClickListener { DemoExample.load(controller) { assets.open(it) } }

        // Operate layer: candidate generation, preview and export.
        bindOperate(savedInstanceState)

        // Global recovery action next to the status line (not part of the layer navigation).
        retryRecoveryButton = findViewById(R.id.retryRecoveryButton)
        retryRecoveryButton.setOnClickListener { controller.retryRestore() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                controller.state.collect { render(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        atomView.onResume()
    }

    override fun onPause() {
        atomView.onPause()
        super.onPause()
    }

    private fun render(s: SessionController.State) {
        atomView.setContent(s.structure, s.requestedDisplayMode)
        atomView.showGroups(s.selection)

        val canOpen = s.phase != SessionController.Phase.LOADING
        openCifButton.isEnabled = canOpen
        emptyOpenButton.isEnabled = canOpen
        val offerExample = DemoExample.isOffered(s)
        tryExampleButton.isEnabled = offerExample
        tryExampleButton.visibility = if (s.canRetryRestore) View.GONE else View.VISIBLE
        exampleNote.visibility = tryExampleButton.visibility

        val message = s.message
        messageView.text = message?.text
            ?: if (s.phase == SessionController.Phase.IDLE) getString(R.string.no_cif_loaded) else ""
        if (message?.isError == true) messageView.setTextColor(getColor(R.color.mv_error)) else messageView.setTextColor(defaultMessageColors)

        retryRecoveryButton.visibility = if (s.showRetryRecovery) View.VISIBLE else View.GONE
        retryRecoveryButton.isEnabled = s.enableRetryRecovery

        renderLayers(s)
        renderViewport(s)
        renderDisplayControls(s)
        renderGroupButtons(s)
        renderOperate(s)
        renderAnalysis(s)
    }

    /** Which layer panel is visible and which navigation button is checked. */
    private fun renderLayers(s: SessionController.State) {
        layerDisplayButton.isChecked = s.layer == Layer.DISPLAY
        layerOperateButton.isChecked = s.layer == Layer.OPERATE
        layerAnalysisButton.isChecked = s.layer == Layer.ANALYSIS
        displayPanel.visibility = if (s.layer == Layer.DISPLAY) View.VISIBLE else View.GONE
        operatePanel.visibility = if (s.layer == Layer.OPERATE) View.VISIBLE else View.GONE
        analysisPanel.visibility = if (s.layer == Layer.ANALYSIS) View.VISIBLE else View.GONE
    }

    /** White canvas states: empty (with the reason after a failed open), loading, or the structure with its overlays. */
    private fun renderViewport(s: SessionController.State) {
        val structure = s.structure
        val loading = s.phase == SessionController.Phase.LOADING
        loadingState.visibility = if (loading) View.VISIBLE else View.GONE
        emptyState.visibility = if (structure == null && !loading) View.VISIBLE else View.GONE
        val failure = s.message?.takeIf { it.isError }
        emptyTitle.text = getString(if (failure != null) R.string.no_structure else R.string.empty_title)
        emptyHint.text = failure?.text ?: getString(R.string.empty_hint)
        // The visible chrome stays minimal (no file name, candidate name or counts above the viewer); the same facts
        // are still announced to screen readers through the viewer's description.
        atomView.contentDescription = if (structure != null) {
            val preview = OperateText.previewLabel(s)
            listOfNotNull(
                getString(R.string.atom_view_description),
                ViewLabels.titleOf(s.sourceName),
                preview?.let { "preview: $it" },
                ViewLabels.summary(structure),
            ).joinToString(". ")
        } else {
            getString(R.string.atom_view_description)
        }
    }

    private fun renderDisplayControls(s: SessionController.State) {
        // Only offered when a valid cell exists; otherwise the view is As loaded and no cell is shown.
        displaySection.visibility = if (s.canChooseDisplayMode) View.VISIBLE else View.GONE
        unitCellButton.isChecked = s.displayMode == DisplayMode.UNIT_CELL
        asLoadedButton.isChecked = s.displayMode == DisplayMode.AS_LOADED
        axesButton.isChecked = s.showAxes
        axisView.visibility = if (s.structure?.lattice != null && s.showAxes) View.VISIBLE else View.GONE
        // The scene viewport gives up the lower-left inset exactly while the key is visible.
        atomView.setReserveGizmo(axisView.visibility == View.VISIBLE)
        val hasStructure = s.structure != null
        findViewById<View>(R.id.resetViewButton).isEnabled = hasStructure
        findViewById<View>(R.id.fitViewButton).isEnabled = hasStructure
    }

    /** Generation, candidate preview and export. Only this layer starts a generation or an export. */
    private fun renderOperate(s: SessionController.State) {
        val ui = OperateUi.of(s)

        generateButton.isEnabled = ui.canGenerate
        cancelGenerationButton.visibility = if (ui.showCancel) View.VISIBLE else View.GONE
        operateProgress.visibility = if (ui.generating) View.VISIBLE else View.GONE
        val note = listOfNotNull(
            getString(R.string.generating_note).takeIf { ui.generating },
            getString(R.string.solver_still_running_note).takeIf { ui.solverStillRunning },
        ).joinToString(" ")
        solverNote.text = note
        solverNote.visibility = if (note.isEmpty()) View.GONE else View.VISIBLE
        generationError.text = ui.failure.orEmpty()
        generationError.visibility = if (ui.failure != null) View.VISIBLE else View.GONE

        val e = ui.ensemble
        resultSection.visibility = if (e != null) View.VISIBLE else View.GONE
        resultDetails.visibility = if (e != null) View.VISIBLE else View.GONE
        if (e != null) {
            resultSummary.text = OperateText.resultSummary(e) + "\n" + OperateText.warningNotice(e)
            // The full original solver text is kept; it is only collapsed, never shortened or filtered.
            val warnings = OperateText.warningLines(e)
            warningCount = warnings.size
            warningsToggle.visibility = if (warnings.isEmpty()) View.GONE else View.VISIBLE
            warningsText.text = warnings.joinToString("\n")
            runDetailsText.text = OperateText.ensembleLines(e).joinToString("\n")
            applyDetailsExpanded()
        }
        if (resultScroll.onState(ui.generating, e, s.layer == Layer.OPERATE)) scrollToResult()

        previewStatus.text = if (ui.hasStructure) OperateText.previewStatus(s) else getString(R.string.no_cif_loaded)
        renderCandidateRows(ui)

        exportSelectedButton.isEnabled = ui.exportSelectedEnabled
        exportAllButton.isEnabled = ui.exportAllEnabled
        exportSelectedButton.setText(if (ui.retry == ExportChoice.SELECTED_CANDIDATE) R.string.retry_export_selected else R.string.export_selected)
        exportAllButton.setText(if (ui.retry == ExportChoice.ALL_CANDIDATES) R.string.retry_export_all_zip else R.string.export_all_zip)
        exportLegacyButton.visibility = if (ui.exportLegacyVisible) View.VISIBLE else View.GONE
        exportLegacyButton.isEnabled = ui.exportLegacyEnabled
        exportLegacyButton.setText(if (ui.retry == ExportChoice.LEGACY_COMMIT) R.string.retry_export_restored else R.string.export_restored)
    }

    private fun bindOperate(saved: Bundle?) {
        operateProgress = findViewById(R.id.operateProgress)
        enumerateButton = findViewById(R.id.enumerateModeButton)
        randomButton = findViewById(R.id.randomModeButton)
        modeExplanation = findViewById(R.id.modeExplanation)
        countLayout = findViewById(R.id.countLayout)
        countInput = findViewById(R.id.countInput)
        seedLayout = findViewById(R.id.seedLayout)
        seedInput = findViewById(R.id.seedInput)
        advancedToggle = findViewById(R.id.advancedToggle)
        advancedBody = findViewById(R.id.advancedBody)
        independentCheck = findViewById(R.id.independentCheck)
        coupledCheck = findViewById(R.id.coupledCheck)
        generateButton = findViewById(R.id.generateButton)
        cancelGenerationButton = findViewById(R.id.cancelGenerationButton)
        solverNote = findViewById(R.id.solverNote)
        generationError = findViewById(R.id.generationError)
        resultSection = findViewById(R.id.resultSection)
        resultSummary = findViewById(R.id.resultSummary)
        resultDetails = findViewById(R.id.resultDetails)
        warningsToggle = findViewById(R.id.warningsToggle)
        warningsText = findViewById(R.id.warningsText)
        runDetailsToggle = findViewById(R.id.runDetailsToggle)
        runDetailsText = findViewById(R.id.runDetailsText)
        controlsScroll = findViewById(R.id.controlsScroll)
        warningsExpanded = saved?.getBoolean(STATE_WARNINGS_EXPANDED) ?: false
        runDetailsExpanded = saved?.getBoolean(STATE_RUN_DETAILS_EXPANDED) ?: false
        warningsToggle.setOnClickListener { warningsExpanded = !warningsExpanded; applyDetailsExpanded() }
        runDetailsToggle.setOnClickListener { runDetailsExpanded = !runDetailsExpanded; applyDetailsExpanded() }
        applyDetailsExpanded()
        previewStatus = findViewById(R.id.previewStatus)
        candidateContainer = findViewById(R.id.candidateContainer)
        exportSelectedButton = findViewById(R.id.exportSelectedButton)
        exportAllButton = findViewById(R.id.exportAllButton)
        exportLegacyButton = findViewById(R.id.exportLegacyButton)
        findViewById<TextView>(R.id.limitsText).text = OperateText.limitsLine()

        // Defaults are set here; typed text is restored by the framework (same view ids in both orientations).
        countInput.setText(OperateForm.DEFAULT_COUNT.toString())
        seedInput.setText(OperateForm.DEFAULT_SEED.toString())
        method = saved?.getString(STATE_METHOD)?.let { w -> DisorderMethod.values().firstOrNull { it.wire == w } } ?: DisorderMethod.ENUMERATE
        advancedExpanded = saved?.getBoolean(STATE_ADVANCED_EXPANDED) ?: false
        applyMethod()
        applyAdvancedExpanded()

        enumerateButton.setOnClickListener { method = DisorderMethod.ENUMERATE; applyMethod() }
        randomButton.setOnClickListener { method = DisorderMethod.RANDOM; applyMethod() }
        advancedToggle.setOnClickListener { advancedExpanded = !advancedExpanded; applyAdvancedExpanded() }

        val clearErrors = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                // Only the user's own typing (which needs focus) dismisses messages; a framework restore must not.
                if (!countInput.hasFocus() && !seedInput.hasFocus()) return
                countLayout.error = null
                seedLayout.error = null
                controller.clearGenerationError()
            }
        }
        countInput.addTextChangedListener(clearErrors)
        seedInput.addTextChangedListener(clearErrors)
        countInput.setOnEditorActionListener { _, _, _ -> countInput.clearFocus(); false }
        seedInput.setOnEditorActionListener { _, _, _ -> seedInput.clearFocus(); false }

        generateButton.setOnClickListener { generate() }
        cancelGenerationButton.setOnClickListener { controller.cancelGeneration() }
        exportSelectedButton.setOnClickListener { startExport(ExportChoice.SELECTED_CANDIDATE) }
        exportAllButton.setOnClickListener { startExport(ExportChoice.ALL_CANDIDATES) }
        exportLegacyButton.setOnClickListener { startExport(ExportChoice.LEGACY_COMMIT) }
    }

    /** Validates the form first; an invalid form never reaches the controller or Python. */
    private fun generate() {
        val parsed = OperateForm.parse(
            OperateForm.Input(
                method = method,
                countText = countInput.text?.toString().orEmpty(),
                seedText = seedInput.text?.toString().orEmpty(),
                independentAssemblies = independentCheck.isChecked,
                coupled = coupledCheck.isChecked,
            ),
        )
        countLayout.error = parsed.countError
        seedLayout.error = parsed.seedError
        val request = parsed.request
        if (request == null) {
            (if (parsed.countError != null) countInput else seedInput).requestFocus()
            return
        }
        controller.generateCandidates(request)
    }

    private fun applyMethod() {
        enumerateButton.isChecked = method == DisorderMethod.ENUMERATE
        randomButton.isChecked = method == DisorderMethod.RANDOM
        seedLayout.visibility = if (method == DisorderMethod.RANDOM) View.VISIBLE else View.GONE
        seedLayout.error = null
        modeExplanation.setText(if (method == DisorderMethod.RANDOM) R.string.random_explanation else R.string.enumerate_explanation)
    }

    /** Warnings and run details start collapsed; the toggle always shows the warning count so they are never hidden. */
    private fun applyDetailsExpanded() {
        warningsText.visibility = if (warningsExpanded && warningCount > 0) View.VISIBLE else View.GONE
        warningsToggle.text = resources.getQuantityString(
            if (warningsExpanded) R.plurals.warnings_toggle_expanded else R.plurals.warnings_toggle_collapsed, warningCount, warningCount,
        )
        warningsToggle.contentDescription = getString(
            if (warningsExpanded) R.string.warnings_toggle_description_expanded else R.string.warnings_toggle_description_collapsed,
        ) + " " + resources.getQuantityString(R.plurals.warnings_toggle_collapsed, warningCount, warningCount)
        runDetailsText.visibility = if (runDetailsExpanded) View.VISIBLE else View.GONE
        runDetailsToggle.setText(if (runDetailsExpanded) R.string.run_details_expanded else R.string.run_details_collapsed)
        runDetailsToggle.contentDescription = getString(
            if (runDetailsExpanded) R.string.run_details_description_expanded else R.string.run_details_description_collapsed,
        )
    }

    /** Once per completed generation: bring the result heading to the top of the panel. Never selects anything. */
    private fun scrollToResult() {
        val target = resultSection
        val observer = controlsScroll.viewTreeObserver
        observer.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (controlsScroll.viewTreeObserver.isAlive) controlsScroll.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (target.visibility != View.VISIBLE) return
                val rect = android.graphics.Rect()
                target.getDrawingRect(rect)
                controlsScroll.offsetDescendantRectToMyCoords(target, rect)
                controlsScroll.smoothScrollTo(0, rect.top)
            }
        })
        controlsScroll.requestLayout()
    }

    private fun applyAdvancedExpanded() {
        advancedBody.visibility = if (advancedExpanded) View.VISIBLE else View.GONE
        advancedToggle.setText(if (advancedExpanded) R.string.advanced_expanded else R.string.advanced_collapsed)
        advancedToggle.contentDescription = getString(
            if (advancedExpanded) R.string.advanced_expanded_description else R.string.advanced_collapsed_description,
        )
    }

    /**
     * The preview choices: the source, a restored version-1 result (only if the session has one) and one row per
     * candidate. Nothing is checked unless the state says it is shown, so no candidate is ever pre-selected.
     */
    private fun renderCandidateRows(ui: OperateUi) {
        val key = listOf(ui.hasStructure, ui.rows, ui.sourceChecked, ui.legacyAvailable, ui.legacyChecked)
        if (key == renderedRows) return
        renderedRows = key
        candidateContainer.removeAllViews()
        if (!ui.hasStructure) return
        addPreviewRow(getString(R.string.preview_source), getString(R.string.preview_source_description), ui.sourceChecked) { controller.selectOriginal() }
        if (ui.legacyAvailable) {
            addPreviewRow(getString(R.string.preview_restored), getString(R.string.preview_restored_description), ui.legacyChecked) { controller.selectCommitted() }
        }
        for (row in ui.rows) addPreviewRow(row.text, row.description, row.checked) { controller.selectCandidate(row.id) }
    }

    private fun addPreviewRow(label: String, description: String, checked: Boolean, onClick: () -> Unit) {
        val button = layoutInflater.inflate(R.layout.view_group_chip, candidateContainer, false) as MaterialButton
        button.apply {
            text = label
            contentDescription = description
            isChecked = checked
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (4 * resources.displayMetrics.density).toInt()
            }
            setOnClickListener {
                onClick()
                // A checkable button flips itself on tap; put the state's truth back even if nothing changed.
                renderedRows = null
                renderOperate(controller.state.value)
            }
        }
        candidateContainer.addView(button)
    }

    /** Read-only facts from the current snapshot. Rebuilt only when the snapshot changes, never by switching tabs. */
    private fun renderAnalysis(s: SessionController.State) {
        val structure = s.structure
        analysisEmpty.visibility = if (structure == null) View.VISIBLE else View.GONE
        analysisContent.visibility = if (structure != null) View.VISIBLE else View.GONE
        val committedShown = s.showing == Showing.LEGACY_COMMIT
        val preview = s.selectedCandidateId.takeIf { s.showing == Showing.CANDIDATE }
        val key = listOf(structure, committedShown, s.sourceName, preview, s.selection, s.loaded)
        if (key == renderedAnalysis) return
        renderedAnalysis = key
        analysisContent.removeAllViews()
        if (structure == null) return
        val facts = AnalysisFacts.of(structure, s.sourceName, committedShown, s.loaded ?: structure, s.selection, preview)
        for (section in AnalysisText.sections(facts)) {
            val heading = TextView(this).apply {
                text = section.title
                setTextAppearance(R.style.MV_Label)
                setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, 0)
            }
            ViewCompat.setAccessibilityHeading(heading, true)
            analysisContent.addView(heading)
            for (line in section.lines) {
                analysisContent.addView(TextView(this).apply {
                    text = line
                    setTextColor(getColor(R.color.mv_ink))
                    textSize = 13f
                    setTextIsSelectable(true)
                })
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        ViewModelProvider(this)[SessionViewModel::class.java].pendingCamera = atomView.captureCamera()
        outState.putBoolean(STATE_APPEARANCE_EXPANDED, appearanceExpanded)
        outState.putString(STATE_METHOD, method.wire)
        outState.putBoolean(STATE_ADVANCED_EXPANDED, advancedExpanded)
        outState.putBoolean(STATE_WARNINGS_EXPANDED, warningsExpanded)
        outState.putBoolean(STATE_RUN_DETAILS_EXPANDED, runDetailsExpanded)
    }

    private fun applyAppearanceExpanded() {
        appearanceBody.visibility = if (appearanceExpanded) View.VISIBLE else View.GONE
        appearanceToggle.setText(if (appearanceExpanded) R.string.structure_appearance_expanded else R.string.structure_appearance_collapsed)
        appearanceToggle.contentDescription = getString(
            if (appearanceExpanded) R.string.structure_appearance_expanded_description else R.string.structure_appearance_collapsed_description,
        )
    }

    /**
     * One row of chips per disorder assembly (a single compact row when there is only an unspecified assembly):
     * "Show All" plus one chip per group of THAT assembly. Choices are independent per assembly and local only.
     */
    private fun renderGroupButtons(s: SessionController.State) {
        val assemblies = s.structure?.assemblies ?: emptyList()
        val key = assemblies to s.selection
        if (key == renderedGroups) return
        renderedGroups = key
        groupContainer.removeAllViews()
        groupSection.visibility = if (s.canSelect) View.VISIBLE else View.GONE
        if (!s.canSelect) return
        val density = resources.displayMetrics.density
        for (assembly in assemblies) {
            val title = DisorderLabels.assemblyTitle(assembly, assemblies.size == 1)
            if (title != null) {
                groupContainer.addView(TextView(this).apply {
                    text = title
                    setTextColor(getColor(R.color.mv_muted))
                    textSize = 12f
                    setPadding(0, (4 * density).toInt(), 0, 0)
                })
            }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val picked = s.selection.groupOf(assembly.key)?.takeIf { it in assembly.groups }
            addGroupButton(row, getString(R.string.show_all), picked == null, getString(R.string.show_all_description) + (title?.let { ", $it" } ?: "")) {
                controller.select(assembly.key, null)
            }
            for (g in assembly.groups) {
                addGroupButton(row, DisorderLabels.groupLabel(g), picked == g, DisorderLabels.groupDescription(assembly, g)) {
                    controller.select(assembly.key, g)
                }
            }
            groupContainer.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        }
    }

    private fun addGroupButton(row: LinearLayout, label: String, checked: Boolean, description: String, onClick: () -> Unit) {
        val button = layoutInflater.inflate(R.layout.view_group_chip, row, false) as MaterialButton
        button.apply {
            text = label
            contentDescription = description
            isChecked = checked
            setOnClickListener { onClick() }
            (layoutParams as LinearLayout.LayoutParams).marginEnd = (4 * resources.displayMetrics.density).toInt()
        }
        row.addView(button)
    }
    private fun openCifFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // No EXTRA_MIME_TYPES: pickers often report .cif / .cif.gz as octet-stream or unknown and would grey them out.
            type = "*/*"
        }
        try {
            openDocumentLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            controller.reportError(getString(R.string.no_picker))
        }
    }

    private fun loadCif(uri: Uri) {
        controller.load(displayNameOf(uri)) { contentResolver.openInputStream(uri) }
    }

    private fun startExport(choice: ExportChoice) {
        val name = controller.beginExport(choice) ?: return
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // application/zip for the archive, chemical/x-cif for a single CIF (see ExportChoice.mimeType).
            type = choice.mimeType
            putExtra(Intent.EXTRA_TITLE, name)
        }
        try {
            createDocumentLauncher.launch(intent)
        } catch (e: ActivityNotFoundException) {
            controller.cancelExport()
            controller.reportError(getString(R.string.no_picker))
        }
    }

    private fun displayNameOf(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) {
        null
    } ?: uri.lastPathSegment

    private companion object {
        const val STATE_APPEARANCE_EXPANDED = "appearance_expanded"
        const val STATE_METHOD = "operate_method"
        const val STATE_ADVANCED_EXPANDED = "operate_advanced_expanded"
        const val STATE_WARNINGS_EXPANDED = "operate_warnings_expanded"
        const val STATE_RUN_DETAILS_EXPANDED = "operate_run_details_expanded"
    }
}
