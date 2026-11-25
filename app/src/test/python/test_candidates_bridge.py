"""Desktop tests for ``bridge.generate_candidates`` (not run by Gradle).

They run the REAL ``mat_viewer.phone.generate_disorder_candidates`` and MolCrysKit, so the sibling upstream checkouts
must be on PYTHONPATH (see test_cif_validation.py). Tests skip when the installed MatterVis lacks the candidates API,
which is the case for the pinned 1d108d0 until the pin is raised.

    set PYTHONPATH=<upstream>/MolCrysKit;<upstream>/MatterVis;app/src/main/python
    python -m pytest app/src/test/python/test_candidates_bridge.py
"""

import copy
import json
import sys
import types
import warnings
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "main" / "python"))

import bridge  # noqa: E402
from cif_validation import _parse, validate_cif_text  # noqa: E402

pytestmark = pytest.mark.skipif(
    bridge.mv is None or getattr(bridge.mv, "generate_disorder_candidates", None) is None,
    reason="installed MatterVis has no generate_disorder_candidates",
)

# Byte-for-byte copy of MolCrysKit tests/data/cif/synthetic_two_assemblies.cif (assemblies A and B; O1 ordered).
TWO_ASSEMBLIES = """data_synthetic_two_assemblies
_chemical_formula_moiety 'H2 O'
_cell_formula_units_Z 1
_space_group_IT_number 1
_space_group_name_H-M_alt 'P 1'
_cell_length_a 12
_cell_length_b 12
_cell_length_c 12
_cell_angle_alpha 90
_cell_angle_beta 90
_cell_angle_gamma 90

loop_
_space_group_symop_id
_space_group_symop_operation_xyz
1 x,y,z

loop_
_atom_site_label
_atom_site_type_symbol
_atom_site_fract_x
_atom_site_fract_y
_atom_site_fract_z
_atom_site_occupancy
_atom_site_disorder_assembly
_atom_site_disorder_group
O1 O 0.5000 0.5000 0.5000 1.0 . .
H1 H 0.5797 0.5000 0.5000 0.6 A 1
H2 H 0.4800 0.5771 0.5000 0.6 B 1
H3 H 0.5000 0.5000 0.5797 0.4 A 2
H4 H 0.5000 0.5771 0.4800 0.4 B 2
"""


@pytest.fixture
def cif(tmp_path):
    path = tmp_path / "cif-123456.cif"  # like the app's private cache copy
    path.write_bytes(TWO_ASSEMBLIES.encode("utf-8"))
    return path


def gen(path, source_name="two.cif", **kwargs):
    kwargs.setdefault("count", 4)
    with warnings.catch_warnings():
        warnings.simplefilter("ignore")
        return json.loads(bridge.generate_candidates(str(path), source_name, **kwargs))


def kept(result):
    return [c["kept_indices"] for c in result["candidates"]]


def messages(result):
    return [w["message"] for w in result["warnings"]]


def cif_symbols(text):
    blocks = _parse_text(text)
    return sorted(str(s) for s in blocks["_atom_site_type_symbol"])


def _parse_text(text):
    import tempfile

    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "c.cif"
        path.write_text(text, encoding="utf-8")
        blocks = _parse(path)
        return {k.lower(): v for k, v in blocks[next(iter(blocks))].items()}


def test_enumerate_returns_every_ordered_candidate_with_provenance(cif):
    result = gen(cif, method="enumerate", count=4, independent_assemblies=True)
    assert "error" not in result
    assert result["method"] == "enumerate" and result["seed"] is None
    assert result["requested_count"] == 4 and result["actual_count"] == 4 and result["unique_count"] == 4
    assert result["independent_assemblies"] is True and result["coupled"] is False
    assert kept(result) == [[0, 1, 2], [0, 2, 3], [0, 1, 4], [0, 3, 4]]
    assert [c["candidate_id"] for c in result["candidates"]] == [f"candidate-00{i}" for i in range(1, 5)]
    assert all(c["duplicate_of"] is None for c in result["candidates"])
    assert result["options"] == {
        "max_candidates": 16,
        "max_source_bytes": 8 * 1024 * 1024,
        "max_payload_bytes": 8 * 1024 * 1024,
    }
    assert result["bridge_schema"] == 1


def test_provenance_carries_base_name_never_the_private_path(cif):
    result = gen(cif, source_name="C:\\Users\\me\\Downloads/../secret/dir/DAP-4 final.cif.gz")
    assert result["source"]["name"] == "DAP-4 final.cif.gz"
    assert set(result["source"]) == {"name", "sha256", "bytes"}
    text = json.dumps(result)
    assert str(cif.parent) not in text and cif.name not in text
    assert all(c["snapshot"]["source"] == "DAP-4 final.cif.gz" for c in result["candidates"])
    # With no display name the base name of the file (not its folder) is used.
    assert gen(cif, source_name=None, count=1)["source"]["name"] == cif.name


def test_source_is_unchanged_and_hash_matches(cif):
    import hashlib

    before = cif.read_bytes()
    result = gen(cif, independent_assemblies=True)
    assert cif.read_bytes() == before
    assert result["source"]["sha256"] == hashlib.sha256(before).hexdigest()
    assert result["source"]["bytes"] == len(before)
    assert list(cif.parent.iterdir()) == [cif]  # nothing written next to the source


def test_default_coupling_returns_fewer_and_keeps_mck_warning(cif):
    result = gen(cif, method="enumerate", count=5)
    assert result["requested_count"] == 5 and result["actual_count"] == 2
    assert kept(result) == [[0, 1, 2], [0, 3, 4]]
    assert any("Multiple multi-group assemblies detected" in m for m in messages(result))
    assert any("requested 5" in m and "none were fabricated" in m for m in messages(result))


def test_two_independent_assemblies_give_the_cross_product(cif):
    coupled = gen(cif, count=8)
    independent = gen(cif, count=8, independent_assemblies=True)
    assert coupled["actual_count"] == 2 and independent["actual_count"] == 4
    # A and B each choose group 1 or 2 independently: H1/H3 x H2/H4.
    assert {tuple(k) for k in kept(independent)} == {(0, 1, 2), (0, 2, 3), (0, 1, 4), (0, 3, 4)}
    assert independent["independent_assemblies"] is True


def test_random_is_seeded_reproducible_and_reports_duplicates(cif):
    result = gen(cif, method="random", count=5, seed=42)
    assert result["method"] == "random" and result["seed"] == 42
    assert result["actual_count"] == 5 and result["unique_count"] < 5
    assert result == gen(cif, method="random", count=5, seed=42)
    first = {}
    for c in result["candidates"]:
        key = frozenset(c["kept_indices"])
        assert c["duplicate_of"] == first.get(key)
        first.setdefault(key, c["candidate_id"])
    dup = next(c for c in result["candidates"] if c["duplicate_of"])
    original = next(c for c in result["candidates"] if c["candidate_id"] == dup["duplicate_of"])
    assert dup["cif"] == original["cif"] and dup["candidate_id"] != original["candidate_id"]
    assert any("repeat an earlier kept_indices" in m for m in messages(result))
    assert result["candidates"] and len(result["candidates"]) == 5  # the duplicates are kept, not removed


def test_random_may_return_fewer_than_requested_and_keeps_mck_warnings(tmp_path):
    # A source whose partial occupancies were made 1.0: MolCrysKit finds fewer than 3 samples and says so itself.
    odd = tmp_path / "odd.cif"
    odd.write_text(
        TWO_ASSEMBLIES.replace(" 0.6 A 1", " 1.0 . .").replace(" 0.6 B 1", " 1.0 . .")
        .replace(" 0.4 A 2", " 1.0 . .").replace(" 0.4 B 2", " 1.0 . ."),
        encoding="utf-8",
    )
    result = gen(odd, method="random", count=3, seed=1)
    assert result["requested_count"] == 3 and result["actual_count"] == len(result["candidates"]) < 3
    assert any("Returning unvalidated candidates" in m for m in messages(result))  # MCK's text is preserved verbatim
    assert any("requested 3" in m and "none were fabricated" in m for m in messages(result))

@pytest.mark.parametrize("kwargs", [
    {"method": "enumerate", "independent_assemblies": True},
    {"method": "random", "seed": 7, "independent_assemblies": True},
    {"method": "random", "seed": 3, "coupled": True},
])
def test_every_cif_matches_its_own_snapshot(cif, kwargs):
    result = gen(cif, count=4, **kwargs)
    assert result["candidates"]
    for c in result["candidates"]:
        assert validate_cif_text(c["cif"]) == len(c["snapshot"]["sites"])
        assert cif_symbols(c["cif"]) == sorted(s["symbol"] for s in c["snapshot"]["sites"])
        # Ordered: every site is fully occupied in this structure.
        assert {s["occupancy"] for s in c["snapshot"]["sites"]} == {1.0}
        # Each candidate keeps exactly the source atoms it reports.
        assert len(c["kept_indices"]) == len(c["snapshot"]["sites"])


@pytest.mark.parametrize("kwargs,code", [
    ({"method": "random"}, "invalid_request"),                       # random requires a seed
    ({"method": "enumerate", "seed": 1}, "invalid_request"),         # enumerate takes no seed
    ({"method": "optimal"}, "invalid_request"),                      # the legacy path is not offered here
    ({"count": 0}, "invalid_request"),
    ({"count": 17}, "limit"),                                         # above the default 16
    ({"method": "random", "seed": -1}, "invalid_request"),
])
def test_invalid_requests_are_reported_with_a_code(cif, kwargs, code):
    result = gen(cif, **kwargs)
    assert result["code"] == code and result["error"]
    assert "candidates" not in result


def test_limits_are_explicit_not_silent(cif):
    over_source = gen(cif, max_source_bytes=100)
    assert over_source["code"] == "limit" and "byte" in over_source["error"]
    over_payload = gen(cif, max_payload_bytes=1024, independent_assemblies=True)
    assert over_payload["code"] == "limit" and "limit" in over_payload["error"]
    raised = gen(cif, count=17, max_candidates=32)
    assert raised.get("actual_count", 0) >= 1 and "error" not in raised


def test_damaged_and_missing_sources(tmp_path):
    damaged = tmp_path / "bad.cif"
    damaged.write_text("data_x\n_cell_length_a 5\n", encoding="utf-8")
    result = gen(damaged)
    assert result["code"] == "invalid_cif" and result["error"].startswith("Invalid CIF:")
    missing = gen(tmp_path / "nope.cif")
    assert "error" in missing and "candidates" not in missing


def test_missing_api_is_reported_as_unavailable(cif, monkeypatch):
    monkeypatch.setattr(bridge, "mv", types.SimpleNamespace())
    result = gen(cif)
    assert result["code"] == "unavailable" and "generate_disorder_candidates" in result["error"]
    monkeypatch.setattr(bridge, "mv", None)
    assert gen(cif)["code"] == "unavailable"


def test_legacy_commit_paths_are_never_used(cif, monkeypatch):
    def boom(*args, **kwargs):
        raise AssertionError("legacy commit path called")

    for name in ("operate_commit_major", "operate_commit_major_with_cif"):
        monkeypatch.setattr(bridge.mv, name, boom)
    assert "error" not in gen(cif, independent_assemblies=True)


REAL = bridge.mv.generate_disorder_candidates if bridge.mv is not None else None


def _wrap(monkeypatch, transform):
    real = REAL

    def api(*args, **kwargs):
        return transform(copy.deepcopy(real(*args, **kwargs)))

    monkeypatch.setattr(bridge.mv, "generate_disorder_candidates", api)


def test_inconsistent_upstream_results_are_rejected(cif, monkeypatch):
    def drop_site(result):
        result["candidates"][1]["snapshot"]["sites"].pop()
        return result

    _wrap(monkeypatch, drop_site)
    result = gen(cif, independent_assemblies=True)
    assert result["code"] == "failed" and "candidate-002" in result["error"] and "inconsistent" in result["error"]

    def bad_cif(result):
        result["candidates"][0]["cif"] = "data_x\n"
        return result

    _wrap(monkeypatch, bad_cif)
    assert gen(cif)["code"] == "invalid_cif"

    def bad_id(result):
        result["candidates"][0]["candidate_id"] = "../../evil"
        return result

    _wrap(monkeypatch, bad_id)
    assert gen(cif)["code"] == "failed"

    def repeat_id(result):
        result["candidates"][1]["candidate_id"] = result["candidates"][0]["candidate_id"]
        return result

    _wrap(monkeypatch, repeat_id)
    assert "Duplicate candidate id" in gen(cif)["error"]


def test_a_failure_in_generation_is_returned_not_raised(cif, monkeypatch):
    def explode(*args, **kwargs):
        raise RuntimeError("solver exploded")

    monkeypatch.setattr(bridge.mv, "generate_disorder_candidates", explode)
    result = gen(cif)
    assert result["code"] == "failed" and "solver exploded" in result["error"]
