"""Desktop tests for the bridge's handling of warnings and private paths in ``generate_candidates``. Not run by Gradle.

A stub ``mat_viewer.phone.generate_disorder_candidates`` returns a small schema-1 result, so these tests need only
MolCrysKit (for CIF validation) on ``PYTHONPATH``; the real-solver tests are in test_candidates_bridge.py.
"""

import json
import sys
import types
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "main" / "python"))

pytest.importorskip("molcrys_kit")

import bridge  # noqa: E402

CELL = "_cell_length_a 12\n_cell_length_b 12\n_cell_length_c 12\n_cell_angle_alpha 90\n_cell_angle_beta 90\n_cell_angle_gamma 90\n"
LOOP = "loop_\n_atom_site_label\n_atom_site_type_symbol\n_atom_site_fract_x\n_atom_site_fract_y\n_atom_site_fract_z\n_atom_site_occupancy\n"
SOURCE = "data_src\n" + CELL + LOOP + "O1 O 0.5 0.5 0.5 1.0\nH1 H 0.58 0.5 0.5 0.6\nH2 H 0.5 0.5 0.58 0.4\n"
CANDIDATE_CIF = "data_c\n" + CELL + LOOP + "O1 O 0.5 0.5 0.5 1.0\nH1 H 0.58 0.5 0.5 1.0\n"
SHA = "0" * 64


def candidate(i, kept, dup=None):
    cid = f"candidate-{i:03d}"
    sites = [{"symbol": "O", "position": [6, 6, 6], "occupancy": 1.0, "disorder_group": "."},
             {"symbol": "H", "position": [7, 6, 6], "occupancy": 1.0, "disorder_group": "."}]
    return {"candidate_id": cid, "index": i - 1, "kept_indices": kept, "duplicate_of": dup, "fingerprint": f"fp{i}",
            "snapshot": {"sites": sites, "bonds": [], "source": "LEAK"}, "cif": CANDIDATE_CIF}


@pytest.fixture
def cif(tmp_path):
    folder = tmp_path / "private cache"
    folder.mkdir()
    path = folder / "cif-8431.cif"
    path.write_text(SOURCE, encoding="utf-8")
    return path


def install(monkeypatch, warnings, candidates=None, seen=None):
    def api(path, **kwargs):
        if seen is not None:
            seen.append((path, kwargs))
        cands = candidates if candidates is not None else [candidate(1, [0, 1]), candidate(2, [0, 1], dup="candidate-001")]
        return {
            "schema_version": 1, "method": kwargs["method"], "requested_count": kwargs["count"], "seed": kwargs["seed"],
            "coupled": kwargs["coupled"], "independent_assemblies": kwargs["independent_assemblies"],
            "actual_count": len(cands), "unique_count": 1, "source": {"path": path, "sha256": SHA, "bytes": len(SOURCE)},
            "warnings": warnings, "candidates": cands,
        }

    monkeypatch.setattr(bridge, "mv", types.SimpleNamespace(generate_disorder_candidates=api))


def run(path, **kwargs):
    kwargs.setdefault("count", 4)
    return json.loads(bridge.generate_candidates(str(path), kwargs.pop("source_name", "two.cif"), **kwargs))


def test_every_mck_warning_is_kept_verbatim_in_order_including_repeats(cif, monkeypatch):
    warnings = [
        {"source": "molcrys_kit", "category": "UserWarning", "message": "Multiple multi-group assemblies detected"},
        {"source": "molcrys_kit", "category": "UserWarning", "message": "Multiple multi-group assemblies detected"},
        {"source": "matter_vis", "category": "notice", "message": "requested 4, returned 2; none were fabricated"},
        {"source": "matter_vis", "category": "notice", "message": "1 sample repeat an earlier kept_indices set"},
    ]
    install(monkeypatch, [dict(w) for w in warnings])
    result = run(cif, method="enumerate")
    assert result["warnings"] == warnings
    assert [c["candidate_id"] for c in result["candidates"]] == ["candidate-001", "candidate-002"]
    assert result["candidates"][1]["duplicate_of"] == "candidate-001"  # duplicates are kept and flagged


def test_the_private_path_is_removed_from_warnings_candidate_metadata_and_errors(cif, monkeypatch):
    path = str(cif)
    folder = str(cif.parent)
    warnings = [
        {"source": path, "category": "UserWarning", "message": f"could not read {path}"},
        {"source": "x", "category": "UserWarning", "message": f"in {folder} the file {cif.name} is odd"},
        {"source": "x", "category": "UserWarning", "message": f"windows style {path.replace('/', chr(92))}"},
        {"source": "x", "category": "UserWarning", "message": "plain text stays plain"},
    ]
    cands = [candidate(1, [0, 1])]
    cands[0]["fingerprint"] = f"fp@{path}"
    install(monkeypatch, warnings, cands)
    result = run(cif, source_name="DAP-4.cif.gz")
    text = json.dumps(result)
    assert folder not in text and cif.name not in text and "private cache" not in text.replace("<private cache>", "")
    assert result["warnings"][0]["message"] == "could not read DAP-4.cif.gz"
    assert result["warnings"][0]["source"] == "DAP-4.cif.gz"
    assert result["warnings"][3]["message"] == "plain text stays plain"
    assert result["source"] == {"name": "DAP-4.cif.gz", "sha256": SHA, "bytes": len(SOURCE)}
    assert result["candidates"][0]["snapshot"]["source"] == "DAP-4.cif.gz"
    assert result["candidates"][0]["cif"] == CANDIDATE_CIF  # the payload is not rewritten


def test_an_error_message_cannot_carry_the_private_path_either(cif, monkeypatch):
    def api(path, **kwargs):
        raise RuntimeError(f"solver crashed reading {path}")

    monkeypatch.setattr(bridge, "mv", types.SimpleNamespace(generate_disorder_candidates=api))
    result = run(cif, source_name="two.cif")
    assert result["code"] == "failed" and "solver crashed reading two.cif" in result["error"]
    assert str(cif.parent) not in json.dumps(result)


def test_the_bounds_are_passed_through_and_reported_not_silently_changed(cif, monkeypatch):
    seen = []
    install(monkeypatch, [], seen=seen)
    result = run(cif, count=3, max_candidates=16)
    assert seen[0][1]["max_candidates"] == 16
    assert seen[0][1]["max_source_bytes"] == 8 * 1024 * 1024 and seen[0][1]["max_payload_bytes"] == 8 * 1024 * 1024
    assert result["options"] == {"max_candidates": 16, "max_source_bytes": 8 * 1024 * 1024, "max_payload_bytes": 8 * 1024 * 1024}
    assert result["actual_count"] == 2 and result["requested_count"] == 3  # fewer than asked is reported, not padded


def test_candidate_cifs_are_validated_in_memory_and_a_bad_one_refuses_the_whole_result(cif, monkeypatch, tmp_path):
    bad = candidate(2, [0, 1])
    bad["cif"] = "data_x\n" + CELL  # no atom sites
    install(monkeypatch, [], [candidate(1, [0, 1]), bad])
    before = sorted(p.name for p in tmp_path.rglob("*"))
    result = run(cif)
    assert result["code"] == "invalid_cif" and "candidate-002" in result["error"]
    assert "candidates" not in result
    assert sorted(p.name for p in tmp_path.rglob("*")) == before  # nothing was written next to the source


def test_a_candidate_whose_cif_and_snapshot_disagree_is_refused(cif, monkeypatch):
    bad = candidate(1, [0, 1])
    bad["snapshot"]["sites"].pop()
    install(monkeypatch, [], [bad])
    result = run(cif)
    assert result["code"] == "failed" and "inconsistent" in result["error"]
