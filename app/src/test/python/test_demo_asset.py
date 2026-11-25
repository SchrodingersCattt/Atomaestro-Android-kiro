"""Desktop tests for the bundled "Try example" CIF (not run by Gradle).

The example is an ORIGINAL synthetic structure written for this app: a flat six-membered carbon ring with one
chloromethyl side chain whose Cl and two H sit in two mirror-related conformations (group 1, occupancy 0.65, Cl above
the ring plane; group 2, occupancy 0.35, Cl below). No water, no experimental or database content.

They run the REAL ``bridge.analyze`` and ``bridge.generate_candidates`` (MatterVis + MolCrysKit) on the asset exactly
as it is bundled in the app, so the sibling upstream checkouts must be on PYTHONPATH (see test_cif_validation.py):

    set PYTHONPATH=<upstream>/MolCrysKit;<upstream>/MatterVis;app/src/main/python
    python -m pytest app/src/test/python/test_demo_asset.py

Tests skip when MatterVis / MolCrysKit cannot be imported or lack the candidates API. Random count=5 seed=42 returned
actual_count=2 on the pinned MolCrysKit for a binary group (observed at runtime); these tests have not been re-run
on this new file.
"""

import json
import sys
import warnings
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / "app" / "src" / "main" / "python"))

import bridge  # noqa: E402
from cif_validation import validate_cif  # noqa: E402

ASSET = ROOT / "app" / "src" / "main" / "assets" / "demo" / "demo-methyl-rotor.cif"
RETIRED_ASSET = ROOT / "app" / "src" / "main" / "assets" / "demo" / "demo-two-assemblies.cif"
DISPLAY_NAME = "demo-methyl-rotor.cif"

needs_mv = pytest.mark.skipif(bridge.mv is None, reason="mat_viewer is not importable")
needs_candidates = pytest.mark.skipif(
    bridge.mv is None or getattr(bridge.mv, "generate_disorder_candidates", None) is None,
    reason="installed MatterVis has no generate_disorder_candidates",
)


@pytest.fixture
def cif(tmp_path):
    """A private copy, like the app's cache copy of whatever the user opens."""
    path = tmp_path / "cif-123456.cif"
    path.write_bytes(ASSET.read_bytes())
    return path


def gen(path, **kwargs):
    kwargs.setdefault("count", 4)
    with warnings.catch_warnings():
        warnings.simplefilter("ignore")
        return json.loads(bridge.generate_candidates(str(path), DISPLAY_NAME, **kwargs))


def test_asset_is_original_synthetic_without_water_or_database_content():
    text = ASSET.read_bytes().decode("utf-8")
    assert "ORIGINAL SYNTHETIC DEMONSTRATION STRUCTURE" in text and "NOT experimental data" in text
    assert "_chemical_formula_sum 'C7 H7 Cl'" in text and "_cell_formula_units_Z 1" in text
    assert "_space_group_name_H-M_alt 'P 1'" in text
    assert "H2O" not in text.upper() and "water" not in text.lower()
    for prefix in ("_database_code", "_cod_", "_journal", "_publ_", "_citation", "_audit_", "_diffrn", "_refine"):
        assert not any(line.startswith(prefix) for line in text.splitlines()), prefix


def test_retired_water_example_is_not_shipped_with_content():
    assert not RETIRED_ASSET.exists() or RETIRED_ASSET.stat().st_size == 0


def test_asset_passes_the_app_cif_validation(cif):
    assert validate_cif(str(cif)) is None  # raises CifValidationError when invalid


@needs_mv
def test_analyze_returns_the_expected_structure_and_leaves_the_file_alone(cif):
    before = cif.read_bytes()
    snapshot = json.loads(bridge.analyze(str(cif)))
    assert "error" not in snapshot, snapshot
    sites = snapshot["sites"]
    symbols = [s["symbol"] for s in sites]
    assert symbols.count("C") == 7 and symbols.count("H") == 9 and symbols.count("Cl") == 2
    assert "O" not in set(symbols)
    assert sorted(s["occupancy"] for s in sites if s["occupancy"] < 1.0) == [0.35] * 3 + [0.65] * 3
    assert sorted(s["occupancy"] for s in sites if s["symbol"] == "Cl") == [0.35, 0.65]
    assert cif.read_bytes() == before and list(cif.parent.iterdir()) == [cif]


@needs_candidates
def test_every_candidate_keeps_the_ordered_scaffold_and_exactly_one_chlorine_conformation(cif):
    result = gen(cif, method="enumerate", count=4)
    assert "error" not in result, result
    assert 1 <= result["actual_count"] <= 2 and len(result["candidates"]) == result["actual_count"]
    for candidate in result["candidates"]:
        # 12 ordered sites + Cl and two hydrogens of one conformation (never both, never neither).
        assert len(candidate["kept_indices"]) == 15
        assert [s["symbol"] for s in candidate["snapshot"]["sites"]].count("Cl") == 1


def _cl_offset_from_ring_plane(candidate):
    """Signed z distance (A) of the single Cl from the mean z of the carbons (ring plane)."""
    sites = candidate["snapshot"]["sites"]
    ring_z = sum(s["position"][2] for s in sites if s["symbol"] == "C") / 7
    (cl,) = [s for s in sites if s["symbol"] == "Cl"]
    return cl["position"][2] - ring_z


@needs_candidates
def test_enumerate_returns_both_distinct_chlorine_positions_above_and_below_the_ring(cif):
    result = gen(cif, method="enumerate", count=4)
    assert "error" not in result, result
    # Both alternatives must be present, so the demo shows two different heavy-atom positions.
    assert result["actual_count"] == 2 and result["unique_count"] == 2
    assert not any(c["duplicate_of"] for c in result["candidates"])
    offsets = sorted(_cl_offset_from_ring_plane(c) for c in result["candidates"])
    assert offsets[0] == pytest.approx(-1.68, abs=0.1) and offsets[1] == pytest.approx(1.68, abs=0.1)
    assert offsets[1] - offsets[0] > 3.0
    # Occupancy is resolved to 1.0 in every ordered candidate.
    for c in result["candidates"]:
        assert {s["occupancy"] for s in c["snapshot"]["sites"]} == {1.0}


@needs_candidates
def test_random_seed_42_count_5_returns_only_the_two_existing_structures_reproducibly(cif):
    # Observed on the pinned MolCrysKit: a truly binary group returns actual_count = 2 for a request of 5.
    # The result is bounded by the two real structures; no repeats are fabricated to reach the requested count.
    result = gen(cif, method="random", count=5, seed=42)
    assert "error" not in result, result
    assert result["actual_count"] == 2 and len(result["candidates"]) == 2
    assert result["unique_count"] == 2
    assert not any(c["duplicate_of"] for c in result["candidates"])
    assert len({round(_cl_offset_from_ring_plane(c), 2) for c in result["candidates"]}) == 2
    assert result == gen(cif, method="random", count=5, seed=42)
