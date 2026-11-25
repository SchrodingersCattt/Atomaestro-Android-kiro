# Third-party dependency and notice inventory

> **DRAFT** — prepared 2026-11-13. Not legal advice; not reviewed by a lawyer or the developer.
> Sources inspected: `requirements.txt`, `app/build.gradle.kts`, repository `LICENSE`, and `app/build/python/pip/release/common/*.dist-info` (a local build artifact of the release variant; it was only read, not copied). No `app/LICENSE` exists; the only license file is the repository-root `LICENSE`.
> **Pins:** `requirements.txt` is the source of truth for versions and git commit SHAs. The version-3 APK's `direct_url.json` identifies MolCrysKit `9616debfdae715c75313263f5cedca1788fddf4a` and MatterVis `5e5901c87974d70d9f66f6f69ceef02ba947a3e2`, matching those requirements URLs. This confirms the two git sources packaged in that APK. The 1.0.1/package-version observations below remain historical unless this document explicitly says they were re-inspected for the version-3 artifact.
> The verified version-3 APK is `MatterVis-APP-261113-191102.apk`, SHA-256 `759FB30B254AC09510F35F88ECE28D6369FBEAA53E33E67291588DDF0961B9A2`. The deliverable normalized Play upload AAB is `MatterVis-APP-261113-191102.aab`, SHA-256 `35027E8FD0A77B820BD73A70B9CB946BD3D73C31D0BCCC865BC8CFAD6957723E`. The AAB was re-signed with the same local upload key to put JAR signature entries first; `bundletool validate` and `jarsigner` verification passed, and all 965 non-signature entries matched the Gradle bundle byte-for-byte. The APK's v2 signing-certificate SHA-256 is `6676723544e090f7721bec6364cdc591bee15e9d72484232ebd79c81a29637eb`, matching 1.0.1. APK/nested-ZIP CRC, `zipalign -P16`, and all 88 ELF PT_LOAD alignments per ABI passed. No Play upload, configuration, or store acceptance was tested. Package contents beyond the verified `direct_url` records and license files below remain outside this inventory's verification.

## 1. This project

| Item | Value |
| --- | --- |
| License text | MIT (`LICENSE`) |
| Copyright line | "Copyright (c) 2026 MatterVis Android contributors" — **[REVIEW]** confirm this is the intended legal copyright holder name |
| applicationId / version | `dev.mattervis.android`, source is 1.0.2 (code 3); this inventory retains version-1.0.0 (code 1) package observations except where version-3 evidence is stated |
| Working tree state | Many files modified/untracked and not committed at time of writing; inventory reflects the working tree |
| Packaged project license (version 3 APK) | The repository-root MIT `LICENSE` is packaged as an app asset; its packaged text independently matched the repository source after line-ending normalization |

## 2. Python packages (version-1 artifact inventory; version-3 git-source and MatterVis-license evidence noted where verified)

`pip` is run with `--no-deps`, so only the packages below were installed into the version-1 artifact (confirmed by the 7 `dist-info` directories found). For version 3, this document verifies the two git `direct_url.json` records described above and the MatterVis license file described below; it does not claim a full package-content or notice re-inspection.

| Package | Version | Provenance | Declared license (METADATA) | License text bundled in dist-info | Status |
| --- | --- | --- | --- | --- | --- |
| numpy | 1.26.2 | Chaquopy Android wheel repository (cp313, android_24) | `Copyright (c) 2005-2023, NumPy Developers.` / Classifier BSD | `LICENSE.txt` (BSD-3 style, "Copyright (c) 2005-2023, NumPy Developers"), `LICENSES_bundled.txt` | Texts present. `LICENSES_bundled.txt` lists vendored parts: lapack-lite (BSD-3-Clause), tempita (MIT), dragon4 (MIT), libdivide (Zlib), Meson (Apache 2.0), meson-python (MIT), spin (BSD-3). Which of these ship in the Android wheel (vs. only the sdist) **[VERIFY]**. The wheel may also bundle compiled third-party libs not covered here **[VERIFY]**. |
| chaquopy-openblas | 0.3.33 | `https://chaquo.com/pypi-upstream/` (extra index) | none in METADATA fields extracted | `LICENSE` ("Copyright (c) 2011-2014, The OpenBLAS Project", BSD-3 style) | OpenBLAS text present. It may redistribute further code (e.g. LAPACK/GotoBLAS2 derivative notices) not shown in this file **[VERIFY]**. |
| chaquopy-libcxx | 180000 | `https://chaquo.com/pypi-upstream/` | none in METADATA | `LICENSE.TXT` (LLVM Project: Apache-2.0 with LLVM Exceptions) | Text present. |
| networkx | 3.4.2 | PyPI (via pip default index; presumably a pure-Python wheel) **[VERIFY index/hash]** | Classifier BSD | `LICENSE.txt` ("NetworkX is distributed with the 3-clause BSD license") | Text present. Copyright holder lines inside the file not extracted here **[VERIFY]**. |
| click | 8.1.8 | PyPI **[VERIFY]** | Classifier BSD | `LICENSE.txt` ("Copyright 2014 Pallets", BSD-3) | Text present. |
| molcrys-kit | 0.8.1.dev21 (version-1 artifact) | version-3 APK `direct_url.json`: git: `github.com/SchrodingersCattt/MolCrysKit` @ `9616debfdae715c75313263f5cedca1788fddf4a` (matches `requirements.txt`) | `MIT` + classifier | `licenses/LICENSE` ("MIT License … Copyright (c) 2025 Ming-Yu Guo") | License-text and metadata observations are from the version-1 artifact; the version-3 APK source commit is verified above. METADATA author is "MolCrysKit Development Team <none@example.com>" — placeholder email, not a contact. Dev-version string means the inspected version-1 build was not a tagged release. |
| matter-vis | 0.0.7.dev62 (version-1 artifact; version-3 wheel version not separately recorded) | version-3 APK `direct_url.json`: git: `github.com/SchrodingersCattt/MatterVis` @ `5e5901c87974d70d9f66f6f69ceef02ba947a3e2` (matches `requirements.txt`) | `MIT` + classifier | Version-3 installed wheel: `LICENSE` with "MIT License … Copyright (c) 2026 Ming-Yu Guo", independently compared with its source text after line-ending normalization. Version-1 artifact: no LICENSE/COPYING/NOTICE found in dist-info, `mat_viewer/`, or `benchmarks/`. | **RESOLVED for the verified version-3 APK:** the previously missing MatterVis MIT text and copyright holder are packaged. The new wheel has identical `mat_viewer` runtime files to the 1.0.1 wheel except generated `_version.py`. This does not complete the package-content, notices-delivery, dependency, or legal review. `benchmarks/` was installed as a top-level package in the version-1 artifact — **[VERIFY]** intended. |

Dependencies declared by upstream but **not installed** (because of `--no-deps`): matplotlib, pillow, ase, scipy, pymatgen, spglib (declared by matter-vis / molcrys-kit `Requires-Dist`). Not shipped per the dist-info listing, but the upstream code may import them at runtime; runtime behavior of optional-import paths **[VERIFY by device testing]**.

Other build-index note: `--extra-index-url https://chaquo.com/pypi-upstream/` is used; the integrity of fetched wheels is not hash-pinned in `requirements.txt` (versions/commit SHAs only).

## 3. Chaquopy runtime and Python interpreter

| Item | Version | Source | License text available locally? |
| --- | --- | --- | --- |
| Chaquopy Gradle plugin / runtime | 17.2.0 | Gradle plugin | Not inspected — **[VERIFY]** Chaquopy's license (MIT per its public project, unconfirmed here) |
| CPython | 3.13 (target) | bundled by Chaquopy | Not inspected — **[VERIFY]** PSF license text and any bundled-library notices (OpenSSL, zlib, SQLite, libffi, bzip2, xz, etc.) that Chaquopy packages |

## 4. Declared Android / JVM dependencies (`app/build.gradle.kts`)

Licenses below are **not read from the repository or Gradle caches** (no network/Gradle use); they are stated as expected by the project's public licensing and must be **[VERIFY]**'d from the resolved artifacts' POM/NOTICE files.

| Artifact | Declared version | Scope | Expected license **[VERIFY]** |
| --- | --- | --- | --- |
| androidx.core:core-ktx | 1.13.1 | implementation | Apache-2.0 |
| androidx.appcompat:appcompat | 1.6.1 | implementation | Apache-2.0 |
| com.google.android.material:material | 1.12.0 | implementation | Apache-2.0 |
| androidx.constraintlayout:constraintlayout | 2.1.4 | implementation | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-ktx | 2.6.2 | implementation | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-ktx | 2.6.2 | implementation | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-android | 1.7.3 | implementation | Apache-2.0 |
| Kotlin stdlib and other transitive AndroidX/Google libraries | resolved by Gradle | transitive | **[VERIFY]** — resolved versions/licenses not enumerated (needs `dependencies` report or release merged-artifact inspection; blocked while Gradle build is running) |
| junit 4.13.2, org.json 20231013, kotlinx-coroutines-test 1.7.3, androidx.test.ext:junit 1.1.5, espresso-core 3.5.1 | — | test / androidTest only | Not packaged in release; listed for completeness |

Android Gradle Plugin 8.10.1 and Gradle 8.11.1 are build tools (not redistributed in the app).

## 5. Required follow-ups (blocking a notices screen / store submission)

0. Note (added later): `app/src/main/python/cif_validation.py` is this project's own code (covered by the root MIT `LICENSE`), not a third-party package. It imports MolCrysKit's CIF parser (`molcrys_kit.io.cif` / `molcrys_kit.compat.cifparse`), so no new dependency is added. `pytest` is used only by the desktop Python tests, is not in `requirements.txt` and is not packaged in the app. Not re-inspected against a built APK/AAB.

1. **[RESOLVED FOR VERSION 3 APK]** The installed MatterVis wheel contains its MIT `LICENSE` with `Copyright (c) 2026 Ming-Yu Guo`, independently compared with the source text after line-ending normalization. Retain the broader package-content, notices-delivery, dependency, and legal-review work below.
2. Decide how notices are delivered to users (in-app screen, `docs`, store listing link). Currently the app has **no** notices screen (not verified beyond manifest/strings listing) and release build has `isMinifyEnabled = false`.
3. Verify packaged contents of the actual signed release APK/AAB (python packages, `.so` libs such as OpenBLAS/libc++, AndroidX transitives) and gather their NOTICE files.
4. Verify numpy's bundled third-party items shipped in the Android wheel.
5. Confirm Chaquopy and CPython notice requirements.
6. Confirm project copyright holder name in `LICENSE` ("MatterVis Android contributors").
7. Legal review of redistribution of an MIT-licensed git-pinned dev version of upstream code.
