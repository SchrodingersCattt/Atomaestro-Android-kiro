# Atomaestro for Android

**Open, inspect, and edit crystal structures on your phone. Send back a new file without changing the original.**

Kiroween 2026 · Frankenstein · [Devpost entry](https://devpost.com/software/atomaestro-for-android) · [Demo video](https://www.youtube.com/watch?v=vFq5Nl9oWs4)

## Try the judge build

1. Download the [v1.0.5 APK](https://github.com/SchrodingersCattt/Atomaestro-Android-kiro/releases/download/v1.0.5/Atomaestro-Android-1.0.5-Kiroween-debug.apk) and the [separate demo CIF](https://github.com/SchrodingersCattt/Atomaestro-Android-kiro/releases/download/v1.0.5/Atomaestro-LH5464-demo.cif). Use Android 7.0+ with OpenGL ES 3.0 and an arm64-v8a or x86_64 device. No account required. The APK is a debug-signed sideload build; if Android rejects an update to an older install, use a clean test device rather than deleting your existing data.
2. In Atomaestro, choose **Open CIF** and select the downloaded file. Go to **Operate → Enumerate → Generate candidates** with the defaults. Tap 001 and 004 to compare two arrangements.
3. Select 004, tap **Export selected CIF**, save under a new name, then reopen the export. It's an alternative ordered candidate for review, not a simulation recommendation. The source stays untouched.

The [release page](https://github.com/SchrodingersCattt/Atomaestro-Android-kiro/releases/tag/v1.0.5) has checksums, exact APK source and sample attribution. The release CIF is the published-coordinate reconstruction shown in the video, not the bundled synthetic example.

## What Kiro changed

We connected a new Kotlin Android workflow to the existing Atomaestro and MolCrysKit Python libraries. We used Kiro CLI and the [CIF disorder spec](https://github.com/SchrodingersCattt/Atomaestro-Android-kiro/blob/v1.0.5/.kiro/specs/cif-disorder.md#5-disorder-candidates-preview-and-export-operate-layer) to keep **preview** separate from **export** across that bridge. The [Kotlin regression tests](https://github.com/SchrodingersCattt/Atomaestro-Android-kiro/blob/v1.0.5/app/src/test/java/dev/mattervis/android/OperatePanelTest.kt#L163-L195) check that generation does not auto-select a candidate, that **Export selected** stays disabled until selection, and that preview leaves the loaded source snapshot unchanged. The phone walkthrough shows the complementary file-level check: export under a different name and reopen the result.

## Build and implementation notes

Version `1.0.5` / `versionCode 6` (Kiroween test build) names the app **Atomaestro** (launcher label and header; no "Android" in either), moves the shell to a cool gray-blue palette, compacts the viewer header, keeps the a / b / c orientation key clear of the structure and cell outline, and replaces the bundled water example with an original synthetic organic one. The `applicationId` (`dev.mattervis.android`), Kotlin package, internal theme names, signing, pip pins and the pinned MatterVis / MolCrysKit commits are unchanged. Version `1.0.4` / `versionCode 5` had renamed the display name to "Atomaestro Android"; the older MatterVis names below describe the upstream project or earlier releases.

### Shell, header and orientation key (1.0.5)

- **Palette.** Dark navy ink (`mv_ink` `#14213D`) on a muted slate shell (`mv_soft` `#E6EBF2`); actionable controls use a brighter soft blue (`mv_accent` `#8DB4F5`, dark ink text) with a deeper blue (`mv_accent_strong` `#2F5FC4`) for outlines, selected-chip borders and the progress indicator. Contrast ratios (WCAG, computed from the resource values and recomputed by `ShellThemeTest`): ink on slate about 13:1, secondary text about 6.3:1, outline text about 4.9:1, ink on the blue fill about 7.6:1, control boundaries about 3.2:1. The structure canvas stays white, and element (CPK / MatterVis) colours in `ElementStyle.kt` are not touched.
- **Header.** One row: the product name (accessibility heading) and **Open CIF**. The file name, candidate preview name and atom / bond counts are no longer shown above the viewer. They are still announced in the viewer's content description (TalkBack) and listed in Operate (preview status) and Analysis. All Display, Operate and Analysis controls stay where they were.
- **Orientation key.** `GizmoInset` reserves a screen-space inset in the viewer's lower-left corner (a bottom strip in portrait, a left strip in landscape) while the key is shown. `MatterVisRenderer` draws the scene only in the remaining viewport (the camera is fitted to that viewport's aspect, so the cell outline and atoms are not clipped) and `AxisTripodView` draws the key only inside the inset using the same function. The same applies to candidate previews. The inset is dropped when the viewer is too small to keep a 32 px scene, the key is capped at 30% of the short side, and the renderer clears the whole surface first and restores viewport, depth-mask and blend state after every frame. The key is still drawn with Canvas (no GL text), so it needs no extra GL state. Landscape layout and control switching were checked on a Xiaomi Civi 5 Pro.

Kiroween 2026 Frankenstein entry. Open a CIF (`.cif` or `.cif.gz`) from the system file picker, rotate a ball-and-stick view whose atom opacity is the crystallographic occupancy, and work with it through MatterVis's three layers: **Display**, **Operate** and **Analysis**.

The existing Atomaestro and MolCrysKit Python libraries are pinned to PyPI versions in `requirements.txt`. Their prior work is reused; the Android workflow is the Kiroween entry.

## Toolchain

| Item | Version |
| --- | --- |
| Gradle wrapper | 8.11.1 (checksum pinned) |
| Android Gradle Plugin | 8.10.1 |
| Chaquopy | 17.2.0, Python 3.13 |
| compileSdk / targetSdk / minSdk | 36 / 36 / 24 |
| ABIs | `arm64-v8a`, `x86_64` only |
| JDK | 17 |

Pip dependencies in `requirements.txt` are pinned to exact versions. NumPy 1.26.2 is resolved at build time from Chaquopy's Android wheel repository (`cp313`, `android_24`, for both ABIs); no local wheels are needed. To add extra local wheels, set `MATTERVIS_WHEELS_DIR` to a directory containing them.

Chaquopy needs a host Python with the same major.minor as the app (3.13) to run pip. The build uses, in order:

1. `MATTERVIS_BUILD_PYTHON` (path or command name of a Python 3.13), if set;
2. otherwise `py -3.13` on Windows, or `python3.13` elsewhere.

```bash
# Linux / macOS
export MATTERVIS_BUILD_PYTHON=/path/to/python3.13
# Windows PowerShell
$env:MATTERVIS_BUILD_PYTHON = "C:\path\to\python.exe"
```

## Running Unit Tests

Debug unit tests are pure Kotlin and need no device and no secrets:

```bash
./gradlew testDebugUnitTest assembleDebug
```

They cover snapshot rules (alpha is the site occupancy scaled to 0–255; dynamic disorder groups; group visibility), `.cif`/`.cif.gz` input handling, snapshot parsing, session control (stale loads/commits, export state and SAF safety), scene/instance geometry, and the Unit cell / As loaded display (cubic and triclinic wrapping, canonical vs computed fractions, invalid-cell fallback, bond vectors and self-image bonds after wrapping, boundary replicas (`BoundaryReplicaTest`: real DAP-4 689 spheres / 616 sticks, boundary-crossing, corner, triclinic, mixed-group, periodic-chain and framework cases, copy budget), cell-edge geometry, fit bounds, home camera, axis-label bounds, mode switching without data mutation).

The layer tests (`LayerBoundaryTest`, `AnalysisFactsTest`) run the real session controller against a counting backend: layer switches and Display controls never call analysis, generation or export and never change the snapshot; Analysis values are compared with the underlying snapshot. `OperatePanelTest` covers the Operate panel without Android: form validation (count 1..16, explicit unsigned 32-bit seed for Random, no seed for Enumerate), that no candidate is ever selected implicitly, preview/Analysis switching, duplicate markers, warnings and counts, CIF vs ZIP MIME types, export retry/cancel states, restored version-1 sessions, and the resource/layout contract (no Commit Major text, required controls, `versionCode = 6` / `versionName = "1.0.5"`). For recorded results see [Recorded test evidence](#recorded-test-evidence-version-2-iteration).

The Python CIF-validation tests are **not** part of this Gradle command; see [Running the Python tests](#running-the-python-tests).

## Supported CIF input and its limits

Before MolCrysKit reads a file, the Python bridge runs `app/src/main/python/cif_validation.py` (`validate_cif`) and returns an `Invalid CIF: ...` error instead of a structure when the file is damaged or cannot be represented. This exists because MolCrysKit's reader is permissive: it would turn a missing cell into a 10 Å cube and a missing or unreadable coordinate into (0, 0, 0), which would show an invented structure. What the check enforces, from the code:

- **Fractional coordinates are required.** `_atom_site_fract_x/y/z` must be present, numeric (CIF syntax such as `0.1234(5)` and exponents is accepted) and not `?` or `.` for every atom. A CIF that has only Cartesian coordinates (`_atom_site_Cartn_x/y/z`) is **rejected**; the app does not convert them.
- **Cell lengths are required.** `_cell_length_a/b/c` must each have exactly one positive numeric value; they are never defaulted. Cell angles may be omitted (taken as 90°); if given they must be strictly between 0° and 180° and describe a cell with non-zero volume.
- **Atom loop must be complete.** An `_atom_site_label` loop with at least one row is required, and the coordinate columns (and the other per-atom columns it checks, such as occupancy and disorder group) must have as many values as there are labels, otherwise the loop is reported as truncated. A negative occupancy is rejected; an unknown (`?`/`.`) occupancy is accepted.
- **Only the first data block is used**, the same block MolCrysKit reads. Later `data_` blocks are neither validated nor displayed. A file with no data block is rejected.
- Files that are not valid UTF-8 text, or that cannot be parsed or read, are rejected with a message. `.cif.gz` files are decompressed in Kotlin first, so the same rules apply to the decompressed content.

The check uses the same CIF parser as MolCrysKit (tokenizing, quoting, multi-line fields, comments and loop column order behave as in the real read), only reads the file and never modifies it. For a valid CIF it does not change what MolCrysKit returns. It is a sanity check, not a full CIF dictionary validator: it does not check symmetry operators, chemistry or the physical plausibility of positions. In `bridge.py` it is called in `analyze`, `show_group`, `commit_major` and `commit_major_with_cif`, after the check that the upstream `mat_viewer.phone` module is importable (and, for `commit_major_with_cif`, that the upstream commit-with-CIF API exists); in those two cases the upstream error is reported first. Validation of the commit paths is exercised by the Python tests below, not by the Kotlin tests. The Kotlin unit tests use a fake backend and do not run this Python code.

## Running the Python tests

The validation tests are in `app/src/test/python/test_cif_validation.py`. They are desktop pytest tests, **separate from Gradle**: `./gradlew testDebugUnitTest` does not run them, and neither does CI-style `./gradlew build`. They need a host Python with `pytest`, `numpy`, `networkx` and `click` installed (pytest is not in `requirements.txt`), and the sibling upstream checkouts on `PYTHONPATH`. Use the upstream directory layout `<parent>/upstream/MolCrysKit` and `<parent>/upstream/MatterVis`, or point `MATTERVIS_UPSTREAM` at the directory that contains `MolCrysKit` and `MatterVis`; the real-structure fixtures (DAP-4, ZIF-4) are read from there and those tests are skipped when the files are absent.

```powershell
# Windows PowerShell, from the repository root
$env:MATTERVIS_UPSTREAM = "<path to the upstream directory>"
$env:PYTHONPATH = "<upstream>\MolCrysKit;<upstream>\MatterVis;app\src\main\python"
python -m pytest app/src/test/python
```

```bash
# bash equivalent
MATTERVIS_UPSTREAM=<upstream dir> \
PYTHONPATH=<upstream>/MolCrysKit:<upstream>/MatterVis:app/src/main/python \
python -m pytest app/src/test/python
```

Each test runs against MolCrysKit's bundled `compat` CIF parser (the one the Android app uses) and, when `pymatgen` is installed, also against pymatgen's parser. Tests that need `pymatgen`, `mat_viewer` or the upstream CIF files skip themselves when they are missing. Re-run them yourself; this README is not a guarantee that they pass on your checkout. The result observed so far is listed under [Recorded test evidence](#recorded-test-evidence-version-2-iteration).

## Recorded release evidence

Version `1.0.2` / `versionCode 3` (`applicationId dev.mattervis.android`) is the current candidate-based Operate build. The following facts were observed for this build; they do not establish store readiness.

- **Build and Kotlin tests:** After Kiro fixed an incremental test-compilation issue, `assembleDebug`, `testDebugUnitTest`, signed `assembleRelease`, and `lintVitalRelease` passed. The full Kotlin suite had 362 passing tests.
- **Signed APK:** `MatterVis-APP-261113-191102.apk` is `1.0.2` / code `3`, `applicationId dev.mattervis.android`, targetSdk 36, minSdk 24, with `arm64-v8a` and `x86_64` only. Its SHA-256 is `759FB30B254AC09510F35F88ECE28D6369FBEAA53E33E67291588DDF0961B9A2`. Its v2 signing-certificate SHA-256 is `6676723544e090f7721bec6364cdc591bee15e9d72484232ebd79c81a29637eb`, matching 1.0.1. APK and nested-ZIP CRC checks, `zipalign -P16`, and all 88 ELF PT_LOAD alignments per ABI passed. `direct_url.json` identifies MolCrysKit `9616debfdae715c75313263f5cedca1788fddf4a` and MatterVis `5e5901c87974d70d9f66f6f69ceef02ba947a3e2`.
- **License files:** The installed MatterVis wheel includes its MIT `LICENSE` with `Copyright (c) 2026 Ming-Yu Guo`; the Android repository's MIT `LICENSE` is also packaged as an app asset. Both packaged texts were independently compared with their respective source texts, allowing line-ending normalization.
- **AAB candidate:** `MatterVis-APP-261113-191102.aab` has SHA-256 `35027E8FD0A77B820BD73A70B9CB946BD3D73C31D0BCCC865BC8CFAD6957723E`. It was re-signed with the same local upload key to place JAR signature entries first. `bundletool validate` and `jarsigner` verification passed, and all 965 non-signature entries matched the Gradle bundle byte-for-byte. This is an upload candidate only; no Play upload, configuration, or store acceptance was tested.
- **16 KiB emulator:** On an Android 16 x86_64 / 16 KiB emulator, 1.0.2 installed over 1.0.1 with data retained and restored the prior DAP-4 candidate at 336 atoms / 312 bonds. The earlier 2.5 GiB emulator run killed the background app while opening the system picker. With 3 GiB RAM, after that restoration, `synthetic_two_assemblies.cif` opened successfully; Random with count 5, seed 42 and Independent assemblies off returned five samples (two unique and three duplicates), with no implicit selection. Export all created a ZIP with five CIFs. Its seed, kept-index order `[[0,1,2],[0,1,2],[0,3,4],[0,1,2],[0,1,2]]`, ZIP CRC and every per-file SHA-256 matched. This does not add a 1.0.2 DAP-4 generation claim beyond the upgrade/reopen restoration.
- **Python bridge tests:** Against the latest local MatterVis `5e5901c` and MolCrysKit `9616deb` source, 154 tests passed with 83 warnings.
- **Upstream status:** MolCrysKit PR #225 at `9616deb` is MERGEABLE/CLEAN with 14 successful checks and 1 skipped check. MatterVis PR #284 at `5e5901c` is MERGEABLE/CLEAN with 9 successful checks. The browser retry of a previously failed camera UI job occurred on the older `6c6bd9a` head and is not evidence for `5e5901c`.
- **Historical 1.0.1 evidence:** The full Android 16 x86_64 / 16 KiB random, enumerate, ZIP, DAP-4, invalid-file, recovery, and export checks were performed on 1.0.1 or its same-runtime sources. They are historical 1.0.1 evidence, not 1.0.2 runtime tests. The new MatterVis wheel has identical `mat_viewer` runtime files to the 1.0.1 wheel except generated `_version.py`.
- **Still unverified:** Xiaomi and other physical-device behavior, arm64 16 KiB runtime, Play signing/configuration, store acceptance, third-party license inventory review, privacy/legal review, channel updates, and store submission remain unverified.

The older version-1 results in `docs/release/04-release-checklist.md` (225 unit tests, 83 Python tests, version-1 APK/AAB hashes, and the DAP-4 16 KiB emulator run with "Commit Major") remain historical evidence for 1.0.0 only.

The disorder-candidate backend has its own desktop tests in the same folder: `test_candidates_bridge.py` (real MatterVis solver; skipped without the candidates API), `test_candidate_validation.py` (in-memory `validate_cif_text`, compared with the file-based check) and `test_candidate_scrub.py` (warnings kept verbatim, private paths removed, bounds reported). The Kotlin side (`CandidateEnsembleParserTest`, `CandidateZipTest`, `CandidateControllerTest`) runs with `testDebugUnitTest`.


## Bundled demonstration example ("Try example")

Version `1.0.3` / `versionCode 4` adds one secondary button, **Try example**, to the empty state under **Open CIF**, so someone without a CIF (for example a judge using a hosted emulator) can open a structure. It is not a fourth layer: the navigation is still exactly Display / Operate / Analysis.

- **Asset (1.0.5, split-chlorine revision).** `app/src/main/assets/demo/demo-methyl-rotor.cif` (file name kept; it no longer describes the content) is an **original, invented** structure written for this app, replacing the earlier water-based example (an upstream MolCrysKit test fixture) and the H-only methyl rotor. It is a flat six-membered carbon ring (ideal hexagon, C-C 1.39 Å, C-H 1.08 Å) with one chloromethyl side chain (C-C 1.51 Å, C-Cl 1.78 Å, C-H 1.09 Å, formula sum C7 H7 Cl). The ring, the CH2 carbon and the five ring hydrogens are ordered (occupancy 1.00). The chlorine and the two CH2 hydrogens are disordered over two mirror-related conformations about the ring-CH2 bond, one assembly A with two groups: group 1 (`Cl1A`, `H7A`, `H7B`, occupancy 0.65, Cl above the ring plane) and group 2 (`Cl1B`, `H7C`, `H7D`, occupancy 0.35, Cl below it). The two Cl positions are about 3.4 Å apart. It sits alone in an orthogonal P 1 cell (11.0 x 9.0 x 8.0 Å, Z = 1), more than 4 Å from its own periodic images. It contains no oxygen and no water, no CCDC / CSD / COD content and no publication or deposition tags, and it does not claim to be a real compound (`_chemical_name_common 'synthetic chloromethyl-ring demonstration (not a real compound)'`). It is synthetic teaching data. The file's own comment block says so, and the screen says so too ("Synthetic example for demonstration, not experimental data."). LF line endings; `.gitattributes` turns off line-ending conversion for `app/src/main/assets/demo/*.cif`. `DemoExampleTest` checks the content, tags and geometry of the file.
- **Retired asset.** `demo/demo-two-assemblies.cif` (the water example) is emptied and must be deleted from version control (`git rm`); `DemoExampleTest.retiredWaterExampleDoesNotShipItsContent` accepts only an absent or empty file.
- **Attribution.** Nothing is copied from MolCrysKit or any database for this example; the coordinates were written by hand from ideal geometry. The MIT licence text packaged in the app is unchanged under `app/src/main/assets/licenses`.
- **Behaviour.** The button calls `SessionController.load("demo-methyl-rotor.cif") { assets.open("demo/demo-methyl-rotor.cif") }` (`DemoExample.kt`), so copy, validation, Python analysis, the recovery record and error messages are the normal ones. It is offered only while no structure is open, nothing is loading, and no kept session is waiting for **Retry recovery**; it never loads by itself and never replaces an open or restorable session. A missing or unreadable asset appears as the usual load error. No Python or chemistry code was added.
- **Expected results.** Each candidate keeps the 12 ordered sites plus exactly one conformation (Cl + 2 H, 15 sites), so there are exactly 2 distinct structures. Observed at runtime on pinned MolCrysKit for a truly binary group (earlier methyl-rotor file, same group layout): Random with count 5 and seed 42 returned `actual_count = 2`, not 5. The returned set is bounded by the two real structures; no repeated samples are fabricated to reach the requested count. `test_demo_asset.py` asserts, for both Enumerate and Random (count 5, seed 42), 2 candidates, 2 unique, no duplicates, both Cl positions about ±1.68 Å from the ring plane, and a reproducible Random result. These Python tests have not been run on the new file. Preview uses the same cell and camera; the renderer is unchanged.
- **Not verified.** Nothing here claims that a hosted emulator service accepts or runs this build, or that the bridge parses the new file (the desktop Python tests have not been run on it). Portrait/landscape layout of the empty state is checked only by resource-contract unit tests, not on a device.
## The three layers

One white GPU viewport stays on screen; compact navigation labelled **Display**, **Operate**, **Analysis** switches the panel beside/below it. Display is the initial layer and the selection is kept across configuration changes (it lives in the session ViewModel). **Open CIF** is a global action in the header. Switching layers never calls Python and never changes the snapshot, the committed result or the exported CIF.

| Layer | What it contains | Touches Python / data? |
| --- | --- | --- |
| Display | Unit cell / As loaded, disorder-group isolation (nested, only when groups exist), camera Reset and Fit, Axes key toggle | No: view only |
| Operate | Generate several ordered candidates with MolCrysKit `enumerate` or `random`, preview one explicitly, export one CIF or all as a ZIP | Generation goes through `bridge.generate_candidates` (upstream `mat_viewer.phone.generate_disorder_candidates`); the loaded source is never modified; there is no Commit Major action |
| Analysis | Read-only facts of the current immutable snapshot: source name and revision, site / bond counts, lattice vectors and cell parameters, per-element counts and occupancy, disorder groups actually present; an empty state without a CIF | No: no extra analysis call |

Disorder is not a top-level concept: it appears only as a nested Display control and as a fact in Analysis.


## Display modes

For a file with a valid, nondegenerate cell the app opens in **Unit cell** mode: every site is wrapped into the home cell and the 12 cell edges are drawn as a thin neutral stroke, viewed orthographically along the cell normal (for a cubic cell, a square face-on view that can be compared with MatterVis' unit-cell image). **As loaded** shows the positions exactly as MolCrysKit reported them (molecules kept contiguous, some fractional coordinates outside [0, 1)) with no cell outline. The "View" buttons switch between them; with a missing or invalid cell the app stays in As loaded and offers no choice.

Unit cell layout follows MatterVis' desktop `render/boundary_replicas.py` (`BoundaryReplicas.kt`), driven by the canonical covalent bond records and the cell lattice. Each site's home position is its canonical `fractional_position` (when consistent with `position`) or the one computed from `position` and the cell, wrapped into [0, 1). Covalent bonds (disorder groups do not matter, coordination records are ignored) are split into connected components, and integer image potentials are rebuilt from the signed `right_image_shift` (derived from `vector_A` when a snapshot lacks it): `left@q` is bonded to `right@(q+shift)`.

- **Finite molecule** (consistent potentials, narrower than 0.9 cell on every axis): placed with its lowest-index atom in the home cell, then drawn complete at every integer translation that puts one of its atoms in the home cell, or, for an atom within **0.03** fractional units of a face (the desktop `_PERIODIC_FACE_TOL`, same value), on the opposite face (0.99 -> -0.01, 0.01 -> 1.01). The union of translations is applied to the whole molecule, so every home-cell atom shows all of its real bonds on every face, edge and corner, for orthogonal and triclinic cells alike (translations are lattice vectors). DAP-4: 689 displayed spheres and 616 sticks for the 368 sites and 344 bonds of the structure.
- **Periodic network** (a bond cycle with a nonzero image shift, as in a chain, layer or framework such as ZIF-8; or a component at least 0.9 cell wide): never unwrapped as a molecule. Sites stay on their wrapped positions and each bond with a nonzero shift is drawn from both home ends to one shared image endpoint, so growth is linear (at most sites + 2 x bonds spheres).
- **Guards**: at most 27 copies per molecule and 200 000 displayed spheres of copies; beyond that a component falls back to the periodic rule (all bonds still shown). Duplicate or mirrored bond records draw one stick. A `vector_A` that is not a lattice displacement keeps the one-hop endpoint.

Everything here is display geometry only: each displayed sphere is a copy of a real site with its own element, occupancy and disorder group; the structure's sites, bonds and the atom/bond counts shown in the header and Analysis are the real ones, the analysis is not rerun, bonds are not invented (a displayed stick is a copy of one reported record) and coordination records are never drawn as sticks. Switching modes does not change the source, the committed result or the exported CIF.

## Rendering

The structure is drawn on the GPU by an OpenGL ES 3.0 renderer (`MatterVisRenderer` in a `GLSurfaceView`): instanced, shaded spheres and two-colour cylinders in MatterVis colours and radii, depth-tested, with partially occupied sites alpha-blended back to front. There is no CPU rasterization and no WebView.

## Disorder groups (nested Display control)

Groups are discovered from the analysis result, not hardcoded: in the Display layer, and only when groups exist, a generic collapsed "Structure appearance" subsection appears (collapsed by default, state kept across rotation). Expanding it shows "Show All" plus one button per group reported by the Python analysis (`1`, `2`, `3`, …). Selecting a group only changes visibility; it never calls Python or changes the snapshot. Occupancy always drives opacity.

## Operate: candidates, preview and export

The Operate panel generates **several ordered candidate structures** from the loaded CIF. There is no fixed "Commit Major Component" action any more.

- **Method.** `Enumerate` lists up to N distinct ordered structures (it may return fewer). `Random` draws N samples (samples may repeat) and **requires an explicit seed** (default 42, `0..4294967295`); the seed field only appears for Random and Enumerate never sends one. **Candidates** defaults to 5 and must be a whole number from 1 to 16. Invalid input is reported on the field and never reaches Python.
- **Advanced options (collapsed, both off by default).** `Independent assemblies` is only appropriate if the CIF really describes independent disorder assemblies; the app never assumes it. `Couple symmetry copies` makes symmetry copies of a disordered site choose the same alternative.
- **Result.** After a run the panel scrolls once to the result and lists the candidates first (`candidate-001`, `candidate-002`, … in generation order; a repeated sample is marked `· repeats candidate-00N` and is kept, not removed), then the export actions. A compact line shows requested / returned / unique / duplicate counts. **Every** MolCrysKit / MatterVis warning is kept verbatim, collapsed behind a toggle below the exports; the warning count is also shown in the result summary, and method, seed and both option values are under "Run details". Limits (shown under "Advanced options and limits"): at most 16 candidates, source CIF up to 8 MiB, serialized result up to 8 MiB; nothing is truncated, an over-limit run fails with a message. The Generate button is the first action under the form so it is reachable without scrolling on a typical portrait phone (not yet verified on a device).
- **Preview.** Nothing is selected automatically. Tap a candidate to show its own snapshot in the viewport and in Analysis (the Analysis status line and the viewport title say it is a preview); tap **Source (as loaded)** to go back. The loaded source is never modified.
- **Progress and cancel.** A generation shows an indeterminate bar (no percentage exists). **Discard result** stops waiting and drops the result, but the synchronous Python solver cannot be interrupted: it keeps using the CPU until it returns, the panel says so, and a new run waits behind it.
- **Export.** `Export selected CIF` (enabled only after you select a candidate) and `Export all (ZIP)` (every candidate plus `provenance.json`) use the system `ACTION_CREATE_DOCUMENT` picker with `chemical/x-cif` and `application/zip`. The app requests no permissions. A failed write turns the button into a "Retry export …" button; dismissing the picker changes nothing.
- **Restored version-1 sessions.** A session saved by version 1.0.0 that had a committed result is restored with **Restored committed result** (previewable) and **Export restored result**. The app offers no way to create a new commit.

Export never deletes anything. If the export becomes stale (another CIF was loaded or the candidates were regenerated while the save dialog was open) the destination is not even opened; if the write fails an error is shown and the export stays available for retry. The destination may be a pre-existing user document, so the app never calls `DocumentsContract.deleteDocument`.

**Opening another file is transactional.** Choosing a new file with **Open CIF** loads it as a candidate while the current structure, its source, any generated candidates or restored result, the recovery record and the Display / layer / group choices stay untouched and exportable (Generate is disabled meanwhile). Only when the candidate has been copied/decompressed, validated, analysed, parsed and (if possible) saved as the new recovery record does it replace the session. If it fails (unreadable, `Invalid CIF`, analysis or parse error), an error is shown, the previous session stays open and a pending Save dialog for it still exports the same data. Rapid picks: only the newest can win. A save dialog opened for the old session never writes once a replacement was adopted. Limits: a candidate that is already being adopted cannot be cancelled; if the new session's recovery copy cannot be saved, the old recovery record is deliberately kept (so after process death the older document returns) and the warning asks to export/reopen.

**Not verified on a device.** The Operate panel layout, touch targets, TalkBack behaviour, portrait/landscape rotation, the system save dialog for CIF and ZIP, and a real MolCrysKit run on a phone have not been exercised by me; see the release checklist.

## Process-death recovery (bounded, local)

The OS can kill the app process at any time and no app can prevent that. To rebuild the session afterwards, the app keeps a small private copy of it. This section describes what the code in `SessionStore.kt`, `SessionController.kt` and `SessionViewModel.kt` does; **none of it has been verified on a physical device** (see the release checklist).

What is kept, under `noBackupFilesDir/session` (app-private storage, not the Binder saved-state bundle):

- **One local copy of the source CIF**, as plain text, up to **64 MiB** (`CifInput.MAX_PLAIN_BYTES`). For a `.cif.gz` this is the decompressed content.
- **When possible, the generated candidates** (the bridge's schema-1 JSON), up to **16 MiB** (`SessionStore.MAX_ENSEMBLE_BYTES`). They are restored only if they match the saved source by SHA-256; otherwise they are dropped with a message.
- **When possible, a committed result from an earlier version** (the `{"snapshot", "cif"}` JSON), up to **32 MiB**. It is only read back; the app can no longer create one.
- A small `meta.json` naming the record, the source display name (truncated to 256 characters) and exact byte sizes.

Only one record exists at a time. Files are written as `*.part`, synced and renamed, with `meta.json` renamed last, so a reader sees either the previous complete record or the new one.

What is **not** kept: the SAF URI of the source document (so no URI permission is retained and the original file is never touched), the exported CIF destination, and any view state. After a restart the app re-runs the normal analysis on the saved copy. **Layer, disorder-group selection, display mode (Unit cell / As loaded) and camera are not restored**; they return to their defaults (Display layer, Show All, Unit cell where valid, home camera).

Backup: the folder lives in `noBackupFilesDir`, which the Android documentation describes as excluded from backup by its location, and `backup_rules.xml` also excludes `no_backup/`. This is the expected behaviour from the platform contract; the actual contents of device or cloud backups were **not inspected**, and the app makes no claim about what a particular vendor's backup or transfer service does.

When it is cleared:

- loading another CIF replaces the record only once the new one has fully loaded (staged copy, `meta.json` renamed last); a failed or cancelled pick leaves the old record untouched;
- an explicit exit of the app (the ViewModel being cleared, e.g. the user finishes the activity) clears it;
- the CIF validator rejecting a saved file as `Invalid CIF`, or a malformed/inconsistent record, removes it.

Exception: a record that has **not yet been successfully restored** (restore in flight, failed for a reason that is not proof of damage, or awaiting retry) is deliberately *not* erased on exit, because the user never saw that session. It then stays on the device until a restore succeeds, another CIF replaces it, or the app's data is cleared or the app is uninstalled.

Warnings and retry:

- If the session cannot be saved (write failure, no space, size cap) the in-memory session works normally but a persistent warning says that, if the system closes the app, the CIF must be reopened. Once a commit exists whose result could not be saved, the warning says it would be lost and prompts to **Export the CIF now**. A successful export clears that warning.
- If restoring fails for a possibly transient reason (Python start-up, memory pressure, I/O error, unclassified analysis error) the record is kept, an error is shown with a **Retry recovery** action, and the next launch tries again.

Known limitations:

- If the saved commit payload is missing, damaged or unparsable, the source is still restored but the commit is dropped; the app says so and you must commit again to export.
- A record that fails the size or consistency checks is discarded rather than shown, so a corrupted or tampered record results in no restored session, not a partial one.
- Reading is not proof of integrity beyond sizes and parsing: there is no checksum or encryption of the saved files, which are plain files in app-private storage.
- A process killed while a save is in progress leaves either the previous record or the new one; stray `*.part` files are swept on the next launch. Not tested under real low-memory or power-loss conditions.
- Behaviour of OS-level "clear cache/data", vendor task killers, and backup/restore on real devices is **unverified**.

## Release builds

`versionCode` and `versionName` are set explicitly in `app/build.gradle.kts` (`defaultConfig`); raise `versionCode` for every upload.

Signing is configured only through environment variables; nothing is stored in the repository and Gradle never prints their values:

| Variable | Meaning |
| --- | --- |
| `MATTERVIS_RELEASE_STORE_FILE` | Path to the keystore file |
| `MATTERVIS_RELEASE_STORE_PASSWORD` | Keystore password |
| `MATTERVIS_RELEASE_KEY_ALIAS` | Key alias |
| `MATTERVIS_RELEASE_KEY_PASSWORD` | Key password |

The same `release` variant is built twice with different secrets: run each task in its own invocation with that key's environment. The APK is signed with your app signing key, the AAB with the Google Play upload key.

```powershell
# Signed APK with the app signing key
$env:MATTERVIS_RELEASE_STORE_FILE = "<app-signing keystore>"
$env:MATTERVIS_RELEASE_STORE_PASSWORD = "<...>"; $env:MATTERVIS_RELEASE_KEY_ALIAS = "<...>"; $env:MATTERVIS_RELEASE_KEY_PASSWORD = "<...>"
./gradlew assembleRelease        # app/build/outputs/apk/release/

# AAB with the Google upload key (new invocation, different values)
$env:MATTERVIS_RELEASE_STORE_FILE = "<upload keystore>"
# ...set the other three variables for the upload key...
./gradlew bundleRelease          # app/build/outputs/bundle/release/
```

```bash
# bash equivalent
MATTERVIS_RELEASE_STORE_FILE=... MATTERVIS_RELEASE_STORE_PASSWORD=... \
MATTERVIS_RELEASE_KEY_ALIAS=... MATTERVIS_RELEASE_KEY_PASSWORD=... ./gradlew assembleRelease
```

If any variable is missing or empty, or the keystore file does not exist, `assembleRelease`, `bundleRelease` (and `packageRelease`) fail immediately with a message that lists only the variable names. Debug builds and unit tests never need these variables. Note that `./gradlew build` includes release tasks, so use `testDebugUnitTest assembleDebug` without keys.
