# Release checklist

> **DRAFT** — updated 2026-11-13. Nothing has been submitted to Google Play, Xiaomi, Huawei or any other store. No Play Console configuration has been done.
> **Version scope.** The current source is version **1.0.2 / versionCode 3** (candidate-based Operate). The observed version-3 facts are under "Version 3 (1.0.2)" below. The full Android 16 x86_64 / 16 KiB random, enumerate, ZIP, DAP-4, invalid-file, recovery, and export checks are explicitly historical 1.0.1 evidence, not 1.0.2 runtime tests. The separately recorded Python bridge test ran against the latest local MatterVis `5e5901c` and MolCrysKit `9616deb` source; it is not an Android 1.0.2 runtime test. Everything in section B headed "Historical — version 1.0.0" is historical version-1 evidence. The verified normalized AAB is a candidate only; no Play upload or acceptance is claimed.
> **Update 1.0.3 / versionCode 4 (source only).** Adds the bundled `Try example` demo (see README). Not built into a signed APK or AAB, not run on a device or hosted emulator; every 1.0.2 result below remains specific to 1.0.2.
> **Update 1.0.4 / versionCode 5 (source only).** Display rebrand to "Atomaestro Android" (`app_name`, header). applicationId, package, signing and dependency pins unchanged. Not built, not run on a device; earlier results remain specific to their versions.
> Section A = verified by file inspection. Section B = independently observed results. Section C and D = **pending**. "Verified" only covers what is written in the item itself.

## A. Technical checks — verified by file inspection

- [x] `applicationId` / `namespace` = `dev.mattervis.android`; versionName 1.0.2, versionCode 3 (`app/build.gradle.kts`). (Version 2 was 1.0.1 / code 2; version 1 was 1.0.0 / code 1.)
- [x] compileSdk/targetSdk 36, minSdk 24, ABIs `arm64-v8a` + `x86_64` only (`app/build.gradle.kts`). Note: no 32-bit ABIs — devices that are 32-bit only are unsupported.
- [x] Source `AndroidManifest.xml` contains no explicit `<uses-permission>` (this is the source manifest only; see the merged-APK permission result in section B); requires OpenGL ES 3.0 (`uses-feature … required="true"`, so non-GLES3 devices are filtered by Play).
- [x] Single launcher activity, `exported="true"` with only MAIN/LAUNCHER filter.
- [x] Release signing is environment-variable driven; release tasks fail if variables are missing (`app/build.gradle.kts`, README).
- [x] Python requirements are pinned to exact versions / git SHAs in `requirements.txt`, which is the source of truth. The version-3 APK's `direct_url.json` identifies MolCrysKit `9616debfdae715c75313263f5cedca1788fddf4a` and MatterVis `5e5901c87974d70d9f66f6f69ceef02ba947a3e2`, matching those pins. This provenance check does not replace the third-party notice review.
- [x] Repository `LICENSE` (MIT) present.
- [x] Draft store listing, privacy policy and third-party inventory written (this directory).

## B. Technical checks — verified by observed results

### Version 3 (1.0.2) — observed results
Only the facts below were observed for version 3; nothing else is inferred from version-2 runtime evidence.
- [x] After Kiro fixed an incremental test-compilation issue, `assembleDebug`, `testDebugUnitTest`, signed `assembleRelease`, and `lintVitalRelease` passed. The full Kotlin suite had 362 passing tests.
- [x] Signed APK: `MatterVis-APP-261113-191102.apk`; `1.0.2` / code `3`; `applicationId dev.mattervis.android`; targetSdk 36; minSdk 24; `arm64-v8a` + `x86_64`; SHA-256 `759FB30B254AC09510F35F88ECE28D6369FBEAA53E33E67291588DDF0961B9A2`. Its v2 signing-certificate SHA-256 is `6676723544e090f7721bec6364cdc591bee15e9d72484232ebd79c81a29637eb`, matching 1.0.1. APK/nested-ZIP CRC checks, `zipalign -P16`, and all 88 ELF PT_LOAD alignments per ABI passed. `direct_url.json` identifies MolCrysKit `9616debfdae715c75313263f5cedca1788fddf4a` and MatterVis `5e5901c87974d70d9f66f6f69ceef02ba947a3e2`.
- [x] Packaged licenses: the installed MatterVis wheel includes its MIT `LICENSE` with `Copyright (c) 2026 Ming-Yu Guo`, and the Android repository's MIT `LICENSE` is an app asset. Each packaged text independently matched its source after line-ending normalization.
- [x] Play upload AAB candidate: `MatterVis-APP-261113-191102.aab`; SHA-256 `35027E8FD0A77B820BD73A70B9CB946BD3D73C31D0BCCC865BC8CFAD6957723E`. It was re-signed with the same local upload key to put JAR signature entries first. `bundletool validate` and `jarsigner` verification passed, and all 965 non-signature entries matched the Gradle bundle byte-for-byte. This is an upload candidate only; no Play upload, configuration, or store acceptance was tested.
- [x] Android 16 x86_64 / 16 KiB emulator: 1.0.2 installed over 1.0.1 with data retained and restored the prior DAP-4 candidate at 336 atoms / 312 bonds. The earlier 2.5 GiB emulator run killed the background app while opening the system picker. With 3 GiB RAM, after that restoration, `synthetic_two_assemblies.cif` opened successfully. Random with count 5, seed 42 and `Independent assemblies` off returned five samples, two unique and three duplicates, with no implicit selection. Export all created a ZIP with five CIFs; its seed, exact kept-index order `[[0,1,2],[0,1,2],[0,3,4],[0,1,2],[0,1,2]]`, ZIP CRC and every per-file SHA-256 matched. This does not add a 1.0.2 DAP-4 generation claim beyond the upgrade/reopen restoration.
- [x] Python bridge tests against the latest local MatterVis `5e5901c` and MolCrysKit `9616deb` source: 154 passed with 83 warnings. This is a desktop source test, not an Android 1.0.2 runtime test.
- [x] Upstream state recorded for these pins: MolCrysKit PR #225 at `9616deb` is MERGEABLE/CLEAN with 14 successful checks and 1 skipped check. MatterVis PR #284 at `5e5901c` is MERGEABLE/CLEAN with 9 successful checks. The browser retry of the previously failed camera UI job was on older `6c6bd9a`, not `5e5901c`.
- [ ] Xiaomi/other physical-device behavior and arm64 16 KiB runtime remain unverified.
- [ ] Play Console signing configuration, store policies, third-party license inventory review, privacy/legal review, store submission, channel update/install behavior, and store acceptance remain pending.

### Historical — Version 2 (1.0.1) — observed results
The results in this subsection were observed for 1.0.1 or its same-runtime sources. They are historical evidence only and are not version-3 runtime tests.
- [x] `assembleDebug`, `testDebugUnitTest`, signed `assembleRelease`, and `lintVitalRelease` passed. The full Kotlin suite had 362 passing tests.
- [x] Focused MolCrysKit tests: 106 passed. The Python bridge test against the latest local MatterVis `5e5901c` and MolCrysKit `9616deb` source is recorded under Version 3; it is a desktop source test, not a version-2 Android runtime result.
- [x] Signed APK: `1.0.1` / code `2`, `applicationId dev.mattervis.android`, targetSdk 36, minSdk 24, `arm64-v8a` + `x86_64`; SHA-256 `E0BFB118FA79F7CEE08F027121777D688B7D3B372C83B6F0C947AA10B07CB0AB`. Its signing-certificate SHA-256 is `6676723544e090f7721bec6364cdc591bee15e9d72484232ebd79c81a29637eb`, identical to version 1. `zipalign -P16`, ZIP CRC checks including nested Chaquopy archives, and PT_LOAD alignment checks for 88 ELF files per ABI passed. APK `direct_url` metadata matched the MolCrysKit and MatterVis commits pinned in `requirements.txt`.
- [x] Android 16, x86_64, 16 KiB emulator with 3 GiB RAM: the exact v2 APK installed over version 1 without uninstall; it restored the version-1 committed result (11 atoms / 4 bonds) and exported a legacy CIF byte-identical to the pre-update export. `synthetic_two_assemblies.cif` enumerated 4 candidates when requesting 5 with `Independent assemblies`; explicit `candidate-002` preview showed 3 atoms / 2 bonds. Its single-CIF export equalled the corresponding ZIP member; the ZIP contained four CIFs plus `provenance.json`. With `Independent assemblies` off, Random count 5 / seed 42 returned five samples, two unique and three duplicates; the kept-index sequence matched desktop and the exported ZIP hashes and seed were verified. A malformed CIF preserved the prior preview and candidates. After force-stop all five candidates restored; reopening the export showed 3 atoms / 2 bonds. Display independently selected assembly A group 1 and B group 2; rotation changed the viewport. DAP-4 loaded at 368 sites / 344 bonds, then Enumerate requested 2 and returned 2 distinct candidates. `candidate-001` preview showed 336 atoms / 312 bonds. Both candidates were saved in a ZIP with a matching SHA-256 manifest and valid ZIP CRC; `candidate-001` extracted from that ZIP reopened in the same app at 336 atoms / 312 bonds. Independently, both exported CIFs matched regenerated MatterVis/MolCrysKit desktop candidates by kept-index set: source SHA-256, unit cell, element multiset, periodic Cartesian coordinates, and occupancies matched; the maximum periodic-position discrepancy was 3.6e-15 Å, occupancy error was zero, and both had 312 bonds before and after re-import. This validates those tested structures only.
- [x] `bundleRelease` succeeded with a separate upload key. The deliverable normalized Play upload AAB is `MatterVis-APP-261113-170910.aab`, SHA-256 `4B0C7FEE79600FA5FA68E31A46F11417BEAF0EFEA8C5A542273AE91FF0328C73`; its upload-certificate SHA-256 is `1D9D0872F86E951D2C37E3C157BA47E509339685E6CC9669D83E4E0CC5618D33`. It was produced by re-signing the Gradle AAB with `jarsigner` and the same local Play upload key to put signature entries before content. `bundletool validate` and `jarsigner` verification passed, and all 964 non-signature entries were byte-identical to the Gradle output. Self-signed-certificate and no-timestamp warnings are expected. The APK (SHA-256 `E0BFB118FA79F7CEE08F027121777D688B7D3B372C83B6F0C947AA10B07CB0AB`) was not re-signed during this AAB work. This is an upload candidate only; Play Console configuration and store acceptance were not tested.
- [x] Upstream state recorded for these pins: MolCrysKit PR #225 at `9616deb` is mergeable/clean with 14 successful checks and 1 skipped check. MatterVis PR #284 at `6c6bd9a7811d4a528729dd7e1a98883e8f47fde1` is mergeable/clean with 9 successful checks. Its previously failed camera UI job passed on one same-SHA rerun, with no code or test change.
- [ ] Xiaomi version-2 / arm64 runtime, channel update/install behavior, and all physical-device conclusions remain untested. The user reported only that version 1 installed and opened on Xiaomi. A first boot on a 1.5 GiB emulator saw a System UI ANR and low-memory-killer termination during restore; this single emulator event is not a general real-device conclusion.
- [ ] Play Console signing configuration, store policies, privacy/legal review, store submission, arm64 16 KiB runtime, and the user's manual APK test remain pending.

### Historical — version 1.0.0 (versionCode 1) results, observed 2026-11-13
Each result below was observed independently on the **version-1, recovery-enabled** source and artifacts; they are not inferred from one another and are **not** evidence for version 2 or version 3.

### Tests and builds (version 1.0.0, recovery-enabled source, 2026-11-13)
- [x] Android `testDebugUnitTest`: 225 passed, 0 failures.
- [x] `assembleDebug` and signed `assembleRelease` (with lint) succeeded.
- [x] Python CIF-validation suite (desktop pytest, not run by Gradle), run after the recovery changes: 83 passed, 75 warnings.

### Signed APK (version 1.0.0 — historical, superseded; not the version-2 build)
- [x] `app/build/outputs/apk/release/app-release.apk`: 71,526,717 bytes; SHA-256 `AC77C4D73AD77D5A183B237D8A3C6348C6A88B5357163354672493AC16BFFFD8`.
- [x] `apksigner` verification passed, using the app signing key.
- [x] 16 KiB `zipalign` check passed.
- [x] Static ELF inspection: 88 arm64-v8a and 88 x86_64 libraries, no 16 KiB load-alignment failures. (Static inspection only; not a runtime guarantee on every device.)
- [x] Permissions check on the merged signed APK (SHA-256 `AC77C4D7…FFFD8`, above): `aapt dump permissions` shows only the app-defined `dev.mattervis.android.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (signature, protectionLevel 0x2); no INTERNET or storage permission. This is a **permission check only, not a complete component audit** (see the open merged-manifest item below).

### AAB (version 1.0.0 — historical, superseded)
- [x] `app/build/outputs/bundle/release/app-release.aab`: 52,585,162 bytes; SHA-256 `B2D914489BE2AA5223753A084A0A49E2436FF8DE6E8F9AC4E7EC92B017400E28`.
- [x] `bundletool` 1.18.0 `validate` passed; the signing certificate matched the separate upload key.
- [x] No Play Console configuration or submission was done.

### Emulator runtime (version 1.0.0 only; x86_64, 16 KiB page-size, Android 16 test emulator)
> These historical runs used the fixed "Commit Major Component" action, which no longer exists. The historical version-2 Android 16 x86_64 / 16 KiB emulator run is documented in the preceding version-2 results.
- [x] Current APK: opened a `.cif.gz` with 15 sites and committed it to 11 sites / 4 bonds. The app was put in background and its process ended with `am kill`. On relaunch the app reported restoring the committed result; Export was enabled and the exported CIF was byte-for-byte identical to the earlier verified export.
- [x] Current APK, after that test: rejected a truncated CIF with a clear error.
- [x] Current recovery-enabled APK (SHA-256 `AC77C4D7…FFFD8`), independent final check on the 16 KiB Android 16 x86_64 emulator: DAP-4 opened at 368 sites / 344 bonds, was rotated, committed to 336 / 312 and exported. The exported file's SHA-256 is `E321139B8ED5134B03AEB707FFEDBF4469F569FB9400574A1CFCC1F0A452949A`, byte-identical to the previously desktop-verified structure. The current APK then reopened that exact export and displayed 336 / 312.
- [x] Earlier candidate (immediately before the recovery additions) had passed the same DAP-4 sequence; kept as history, superseded by the result above.
- Low-memory note: the app was previously killed by the Android low-memory killer when the document picker was opened on this 2 GB test emulator. The simulated process-kill recovery above is the tested mitigation, **not proof that the OS cannot kill the app**.
- **Not claimed:** arm64 runtime verification; any physical-device verification (no physical device or arm64 runtime test happened).

### Process-death recovery — version 1.0.0 emulator-tested (simulated kill only)
- [x] Simulated process kill (`am kill`) on an x86_64 emulator restored the committed session and allowed identical export (see above).
- [x] DAP-4 open/commit/export/reopen sequence on the current recovery-enabled APK: done on the x86_64 emulator (see above).
- [ ] Real-device check that a killed process restores the session, and that Retry recovery, the "could not be saved" warnings and the "Export the CIF now" prompt behave as described in the README. **Not done** (the emulator check covered only the restore-after-kill path).
- [ ] Confirm on a real device that `noBackupFilesDir/session` is absent from backup / device transfer (the app relies on the platform's location-based exclusion and `backup_rules.xml`; backup contents were **not inspected**). **Unverified.**
- [ ] Confirm replacement and explicit-exit clearing, and that an unresolved transient recovery failure keeps the record, on a real device. **Unverified.**
- [ ] Privacy policy / Data safety form must disclose the local recovery copy (up to 64 MiB source CIF, up to 32 MiB commit JSON from an earlier version, up to 16 MiB generated-candidates JSON, unencrypted, app-private, no SAF URI retained). **Pending review.**
- Known limitations to disclose: layer, disorder-group selection, display mode and camera are **not** restored; a damaged commit payload drops the commit (source is still restored); damaged/inconsistent records are discarded; no checksum or encryption.


### Operate candidates redesign — checklist of what remains
> Version-1 emulator results above were recorded on a build with the fixed "Commit Major Component" action. The candidate-generation / preview / export redesign was fully runtime-tested on version 2 (`versionCode = 2` / `versionName = "1.0.1"`) and remains in version 3 (`versionCode = 3` / `versionName = "1.0.2"`). The version-2 results marked [x] below are historical 1.0.1 evidence, not version-3 runtime tests. Version 3 has the upgrade-and-DAP-4-candidate restoration observation plus the limited 3 GiB `synthetic_two_assemblies.cif` Random/export result recorded above; no version-3 DAP-4 generation result is claimed. Unmarked items have **not** been run.
- [x] `assembleDebug`, `testDebugUnitTest`, signed `assembleRelease`, and `lintVitalRelease` passed (362 Kotlin tests). Focused MolCrysKit tests: 106 passed. The Python bridge test against the latest local MatterVis `5e5901c` and MolCrysKit `9616deb` source (154 passed with 83 warnings) is recorded under Version 3; it is a desktop source test.
- [x] Android 16 x86_64 / 16 KiB emulator: with `synthetic_two_assemblies.cif` and `Independent assemblies` enabled, requesting 5 Enumerate candidates returned 4; explicit preview of `candidate-002` showed 3 atoms / 2 bonds; its CIF equalled the matching member of the four-CIF ZIP with `provenance.json`. Random with `Independent assemblies` off, count 5 and seed 42 returned five samples, two unique and three duplicates; the kept-index sequence matched desktop and the ZIP hashes/seed were verified.
- [x] Version-1 session upgrade/recovery on that emulator: v2 installed over v1 without uninstall, restored the 11-atom / 4-bond committed result and exported its legacy CIF byte-identically. After force-stop, all five generated candidates restored. A malformed CIF preserved the prior preview and candidates. Display independently selected assembly A group 1 and B group 2; rotation changed the viewport.
- [x] Signed version-2 APK checks: SHA-256 and certificate recorded above; `zipalign -P16`, ZIP CRC including nested Chaquopy archives, and PT_LOAD alignment for 88 ELF files per ABI passed. `bundleRelease` and the normalized, re-signed AAB candidate checks passed as recorded above.
- [ ] Emulator and real device: invalid count / seed messages; advanced options collapsed and off by default; Generate reachable before the advanced settings without scrolling on a portrait phone; candidate list, duplicate marker, counts; warnings collapsed below the exports with their count in the summary; no candidate selected after generation.
- [ ] Preview a candidate: viewport title and Analysis say "preview"; "Source (as loaded)" returns; Display layer group choices unaffected.
- [ ] Export through the system save dialog in Xiaomi / Huawei file managers (the emulator export above does not cover them); cancel the dialog; force a write failure and use Retry; confirm no pre-existing document is deleted.
- [ ] Discard result during a long run: confirm the panel says the solver keeps running and that a new run waits. Behaviour of a real MolCrysKit run on a phone (time, memory) is untested.
- [ ] Restore a version-1 session that had a committed result: "Restored committed result" and "Export restored result" shown, no new commit offered; real-device upgrade from 1.0.0 to 1.0.1 **not done**.
- [ ] Transactional open: opening a damaged/invalid file keeps the previous session, candidates and recovery record (unit-tested per README; not run on a device).
- [ ] TalkBack, touch targets (48 dp), soft keyboard in landscape (Operate fields in the 340 dp side column), portrait/landscape rotation with typed values and an expanded Advanced section.
- [ ] Process death after generating: candidates restored only when they match the saved source (README, Operate).
- [ ] Verify the version-3 APK/AAB again from the final committed, tagged release source before distribution; the current APK and normalized-AAB checks are recorded above, but no store acceptance is claimed.
- [ ] Store listing and privacy draft updated for candidates (done in draft text; **[待审阅]** by the user).

### Still open from earlier checks
- [ ] Remaining on-device input-limit checks beyond the truncated CIF: Cartesian-only CIF, CIF without cell lengths, and multi-block CIF showing only the first block — not recorded as tested.
- [ ] Merged-manifest check for added components (activities/services/receivers/providers) — not recorded; the permission check above covers permissions only. Privacy review also remains open.
- [ ] `isMinifyEnabled = false`: decide whether this is acceptable for release.
- [ ] Backup behavior review (`allowBackup=true`; `backup_rules.xml` includes `files/` except `no_backup/`, `data_extraction_rules.xml` includes only shared prefs; the recovery copy lives in `noBackupFilesDir`) — decide to keep or tighten; see privacy draft §4.
- [ ] Notices delivery (in-app/other) decided.
- [ ] Uncommitted work: the working tree has modified/untracked files; nothing was committed. Release must be built from a committed, tagged state **[user decision]**.

## C. Pending — not verified / user-controlled

### Known limitations to disclose
- Candidate generation accepts at most **16** candidates, a source CIF up to **8 MiB**, and a serialized result up to **8 MiB**. Nothing is truncated; an over-limit run fails with a message.
- The Python solver is synchronous and cannot be interrupted. **Discard result** stops waiting and drops the result, but the solver continues using CPU until it returns and a new run waits behind it.
- Cartesian-only CIF (no `_atom_site_fract_*`) is **unsupported** and rejected.
- Only the **first data block** of a CIF is read and displayed.
- **Opening another file is transactional.** Per README and `SessionController`, choosing a new document loads it as a candidate while the current structure, its generated candidates or restored result, and the saved recovery record stay untouched and exportable. Only a fully loaded, validated, parsed file replaces the session; if it fails (e.g. `Invalid CIF`), an error is shown and the previous session stays open. If the new session's recovery copy cannot be saved, the old recovery record is deliberately kept and a warning asks the user to export/reopen. (The earlier wording that the previous work is discarded immediately was incorrect and has been removed.) Not tested on a real device.

### Third-party notices and licensing
- [ ] Third-party notices published.
- [x] The version-3 APK packages the MatterVis MIT `LICENSE` (`Copyright (c) 2026 Ming-Yu Guo`), independently compared with its source text after line-ending normalization; see `03-third-party-inventory.md`. This closes the prior missing-text finding only, not the remaining inventory, notices-delivery, dependency, or legal review.

### Play signing and Google Play
- [ ] Create/choose Play developer account (identity: [placeholder]).
- [ ] User-controlled Play App Signing: enroll, decide app signing key vs. upload key. README states the APK uses the app signing key and the AAB the upload key — **confirm this matches the real Play configuration**.
- [ ] Keystores generated, backed up and stored outside the repository (user responsibility; not documented here).
- [ ] Reserve/create the app entry with package name `dev.mattervis.android`.
- [ ] Data safety form, content rating, target audience, privacy policy URL ([placeholder]).

### Package-name availability
- [ ] Confirm `dev.mattervis.android` is available and owned by the intended developer on Google Play, Xiaomi, Huawei and any other channel. **Unverified**; ownership/domain control of the `dev.mattervis` namespace was not checked.

### Xiaomi / Huawei physical-device testing (not done)
- [ ] Xiaomi (HyperOS/MIUI) real device: install, open `.cif` and `.cif.gz` via picker (including from third-party file managers), rotate/zoom, Unit cell vs As loaded, disorder groups, Operate (Enumerate / Random candidates, preview, Export selected CIF and Export all ZIP), rotation, background/kill/restore.
- [ ] Huawei (HarmonyOS/EMUI) real device: same matrix. Confirm behavior without Google Mobile Services (this app declares none; not tested).
- [ ] OpenGL ES 3.0 rendering on both; confirm the "3D drawing is not available" fallback message path.
- [ ] arm64 runtime confirmation (only an x86_64 emulator has been exercised).
- [ ] Check vendor backup/cleanup/permission dialogs for unexpected data collection prompts.

### Developer / privacy details and store materials
- [ ] Developer identity and support contact ([placeholders]); privacy policy reviewed by legal and published at a stable URL.
- [ ] Final Chinese listing text reviewed (`01-store-listing-zh-CN.md`).
- [ ] Screenshots, icon (current `ic_launcher.xml` is a vector drawable; store icon requirements not checked), feature graphic as required.
- [ ] China-market qualifications (e.g. software copyright certificate, filing requirements) — **requirements not verified here**, check each store's current rules.

### Cross-channel update verification
- [ ] All channels' APKs use the same package name and same signing key, or the consequences of different keys are understood (Play App Signing re-signs with the app signing key; Chinese stores often require their own upload/signing flow). **Not verified.**
- [ ] versionCode strictly increases for each channel's updates; plan a scheme for channel-specific builds.
- [ ] Test update path: install version N from channel A, update with N+1 from channel B on a real device; confirm signature-mismatch behavior is understood.
- [ ] Confirm Play's required `.aab`/`.apk` format per channel.

### Final review
- [ ] Final user review of all release documents and artifacts.

## D. Submission status

No store submission has been made. Version 3 (1.0.2 / code 3) has a verified signed APK and normalized AAB candidate. On the Android 16 x86_64 / 16 KiB emulator, it retained data and restored the prior DAP-4 candidate at 336 atoms / 312 bonds; with 3 GiB RAM, `synthetic_two_assemblies.cif` then opened and the documented Random count-5/seed-42/export-all scenario passed. This is not a version-3 DAP-4 generation result. The full random, enumerate, ZIP, DAP-4, invalid-file, recovery, and export runtime matrix is historical 1.0.1 evidence, and the section-B version-1 hashes and runtime results are historical 1.0.0 evidence. The Python bridge test against the latest local MatterVis `5e5901c` and MolCrysKit `9616deb` source passed 154 tests with 83 warnings; it is a desktop source test, not Android runtime evidence. None of these results establishes Play acceptance, Xiaomi/other physical-device behavior, arm64 16 KiB runtime, channel update/install behavior, store-policy compliance, Play Console signing configuration, or privacy/legal readiness. The source tree is still uncommitted. Everything in section C, the unchecked items in section B, and the user's manual APK test remain pending.
