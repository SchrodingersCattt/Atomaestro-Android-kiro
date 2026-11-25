# CIF Disorder Visualization Requirements

## Functional Requirements

### 1. System File Picker
- App must launch Android's `ACTION_OPEN_DOCUMENT` intent for file selection
- Support CIF file format (`.cif`) and gzip-compressed CIF (`.cif.gz`); gzip is decompressed in Kotlin to a private temp file before Python sees it
- The picker is not restricted by MIME type (providers often report CIF as octet-stream)
- File picker must work with system storage providers (Documents, Downloads, etc.)

### 2. Error Handling
- Invalid CIF files must display a text error message in a TextView
- Before MolCrysKit reads a file, `app/src/main/python/cif_validation.py` (`validate_cif`) rejects it with an `Invalid CIF: ...` error if it is truncated or cannot be represented, so the permissive upstream reader cannot invent a 10 Å cell or (0, 0, 0) positions. It uses MolCrysKit's own CIF parser, only reads the file and never modifies it
- Required: numeric fractional `_atom_site_fract_x/y/z` for every atom; `_cell_length_a/b/c` (exactly one positive value each, never defaulted); a complete `_atom_site_label` loop (all checked per-atom columns have one value per label). Angles default to 90° if absent, must be in (0°, 180°) and give non-zero volume. Negative occupancy is rejected; unknown (`?`/`.`) occupancy is accepted
- Cartesian-only CIFs (`_atom_site_Cartn_*` without fractional coordinates) are rejected, not converted
- Only the first data block is read and validated; later blocks are ignored
- Not a full CIF dictionary validator: symmetry operators, chemistry and plausibility of positions are not checked
- Validation tests: `app/src/test/python/test_cif_validation.py`, desktop pytest run separately from Gradle (see README, "Running the Python tests"); the Kotlin tests use a fake backend and do not exercise it
- Parsing errors must be caught and shown to user
- A failed or superseded load must never leave a previous structure paired with a new file
- Missing upstream API (commit with CIF) must be reported as a UI error

### 3. Occupancy Alpha Visualization
- Atomic sites must be drawn with transparency (alpha) based on occupancy
- Occupancy range: 0.0 (fully transparent) to 1.0 (fully opaque), alpha = occupancy scaled to 0–255
- No CPU rasterization - rendering is on the GPU (OpenGL ES 3.0)

### 4. Disorder Group Isolation (nested Display control)
- Disorder is not a top-level layer and not a permanently visible global panel: it is a nested control inside the **Display** layer, shown only when the analysis reports groups
- Groups are dynamic: every group reported by the Python analysis (`"1"`, `"2"`, `"3"`, …) gets a "Group X" button; none are hardcoded
- Only one group is isolated at a time; selecting a group only changes visibility
- "Show All" displays all atoms regardless of group
- Unknown groups are ignored
- Selecting a group never calls Python and never changes the snapshot, the committed result or the export

### 5. Disorder Candidates, Preview and Export (Operate layer)
- Operate (only in **Operate**) generates several ordered candidates from the loaded CIF with MolCrysKit `enumerate` or `random`, through `bridge.generate_candidates` and upstream `mat_viewer.phone.generate_disorder_candidates`. There is no fixed "Commit Major Component" action
- Enumerate: up to N, may return fewer. Random: N samples, may repeat; needs an explicit seed (0..4294967295, default 42). Candidates: whole number 1..16, default 5. Invalid input is shown on the field and never reaches Python
- Collapsed advanced options (both off by default): `Independent assemblies` (only if the CIF really means independent assemblies; never assumed) and `Couple symmetry copies`
- The panel shows method, requested / returned / unique / duplicate counts, seed, option values and every solver warning. Candidates are `candidate-001`… in order; duplicates are marked and kept. Limits: 16 candidates, 8 MiB source, 8 MiB result; nothing is truncated
- Nothing is selected automatically. Selecting a candidate previews its own snapshot in the viewport and Analysis; "Source (as loaded)" returns. The loaded source is never modified
- Indeterminate progress; "Discard result" stops waiting and drops the result, but the synchronous solver cannot be interrupted (the panel says so)
- "Export selected CIF" (enabled only with an explicit selection, `chemical/x-cif`) and "Export all (ZIP)" (`application/zip`, every candidate plus `provenance.json`) use `ACTION_CREATE_DOCUMENT`; the app requests no permissions; a failed write turns the button into a retry
- A restored version-1 session with a committed result shows "Restored committed result" and "Export restored result"; no new commit can be created
- Export safety: the chosen destination may be a pre-existing user document. A stale export must never open it, a failed export must never delete it. `DocumentsContract.deleteDocument` is never called.
- Switching layers while the save dialog is open does not invalidate the export

### 6. Three Layers
The front end exposes MatterVis' three layers as compact first-level navigation labelled exactly **Display**, **Operate**, **Analysis**, over one persistent white GPU viewport. Display is the initial layer; the selected layer lives in the session (ViewModel) and survives configuration changes. **Open CIF** is a global action in the header (and in the empty state). Switching layers never calls Python, never changes the snapshot and never changes the committed or exported data.

- **Display** (view only): Unit cell / As loaded (offered only for a valid nondegenerate cell), nested disorder-group isolation (only when groups exist), camera Reset and Fit, and the Axes key toggle. None of these invoke Python or alter the chemical snapshot.
- **Operate**: candidate generation (Enumerate / Random), explicit preview, and Export selected CIF / Export all (ZIP) (see 5). Nowhere else.
- **Analysis** (read-only): facts from the current immutable analysis snapshot — source name, snapshot revision, site and bond counts (plus coordination records and periodic-image bonds when present, and the as-loaded counts after a commit), lattice vectors and cell parameters when a valid cell is present, per-element site counts and occupancy, and the disorder groups that are actually present. Opening the tab makes no analysis call. With no CIF open an empty state is shown.

### 7. Unit cell / As loaded display
- For a valid nondegenerate cell the app opens in **Unit cell**: sites are wrapped into the home cell, the 12 true cell edges are drawn as a thin neutral stroke, and the view is orthographic and face-on along the cell normal (a right, b up; a cubic cell is a square, comparable to the MatterVis unit-cell image). Non-orthogonal cells get a small fixed tilt so the skew is visible.
- Wrapping uses the canonical `fractional_position` when present and consistent with `position` (equal modulo whole lattice translations); otherwise fractional coordinates are computed from the Cartesian position with the inverse lattice matrix (older pinned snapshots).
- Covalent bonds keep their canonical `vector_A`, roles, occupancy and valid self-image bonds; where a wrapped bond leaves the home cell the periodic image endpoint is drawn. Coordination records are never sticks. Fit includes cell corners and image endpoints.
- **As loaded** shows the positions as reported with no outline. With a missing or invalid cell the app stays in As loaded. Mode switching is display geometry only: source, committed result and exported CIF are unchanged.
- The a / b / c axis key keeps every arrow and label rectangle inside its bounds in any orientation.

## User Interface Components

### Required UI Elements:
1. Open CIF button (header, global) - launches file picker
2. Layer navigation - Display, Operate, Analysis
3. Display layer - View (Unit cell / As loaded), nested Disorder group buttons ("Show All" plus one per detected group), Camera (Reset, Fit), Axes toggle
4. Operate layer - method, candidate count, seed (Random), advanced options, Generate, Discard result, candidate list, Export selected CIF, Export all (ZIP)
5. Analysis layer - read-only fact sections and an empty state
6. Message TextView - displays status, parsing or processing errors (live region)
7. 3D visualization View - persistent OpenGL ES viewport

Portrait: header, viewport, navigation, bounded scrolling layer panel. Landscape: viewport beside a side column with header, navigation and the scrolling layer panel.

## Technical Constraints

### Android Requirements:
- AGP 8.10.1, Gradle 8.11.1, JDK 17
- compileSdk 36, targetSdk 36, minSdk 24
- ABIs: `arm64-v8a` and `x86_64` only
- No WebView usage

### Python Integration:
- Chaquopy 17.2.0 with Python 3.13; host build Python from `MATTERVIS_BUILD_PYTHON` (fallback `py -3.13` / `python3.13`)
- Pip dependencies pinned exactly in `requirements.txt`; MatterVis and MolCrysKit by git SHA; NumPy from Chaquopy's Android wheels
- Python bridge functions: `analyze(path)`, `generate_candidates(...)` (the old `commit_major_with_cif(path)` remains only so version-1 sessions can be restored)
- Error wrapping: bridge failures surface as errors in the UI
- No local fallback parsing - must use Python bridge

### Bundled example:
- Empty state offers **Try example** (not a layer, no navigation change). It loads `assets/demo/demo-methyl-rotor.cif` through `SessionController.load` only when no structure is open, nothing is loading and no recoverable session is waiting; failures use the normal load error
- The asset is an original synthetic structure (flat carbon ring plus one methyl group whose hydrogens sit in two rotations, occupancies 0.65 / 0.35, no water, no database content); it is synthetic, not experimental data, and says so in its own comments. It replaces the water example from MolCrysKit
- Release 1.0.3 / versionCode 4
- Release 1.0.4 / versionCode 5: display rebrand to "Atomaestro Android" (`app_name` and header `brand`); applicationId, Kotlin package and internal theme names unchanged
- Release 1.0.5 / versionCode 6 (review candidate): product label exactly "Atomaestro"; gray-blue shell palette; compact header (name and Open CIF only); orientation key in its own inset (`GizmoInset`) that the scene viewport never uses

### 3D Visualization:
- OpenGL ES 3.0 renderer in a `GLSurfaceView` (no CPU rasterization, no WebView)
- Dragging rotates, pinch zooms, double tap resets
- Atoms are shaded spheres with occupancy-based alpha
- Bonds are cylinders between visible sites

## Release Build Requirements
- `versionCode` and `versionName` are explicit in `app/build.gradle.kts`
- Signing only via `MATTERVIS_RELEASE_STORE_FILE`, `MATTERVIS_RELEASE_STORE_PASSWORD`, `MATTERVIS_RELEASE_KEY_ALIAS`, `MATTERVIS_RELEASE_KEY_PASSWORD`; no secrets in the repo or logs
- `assembleRelease` (app signing key) and `bundleRelease` (Google upload key) run as separate invocations with different environment values
- Release tasks fail fast if the signing configuration is incomplete; debug builds and unit tests need no secrets
