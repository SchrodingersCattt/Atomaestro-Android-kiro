"""Desktop tests for the bridge CIF validation (not run by Gradle).

    set PYTHONPATH=<MolCrysKit checkout>;<MatterVis checkout>;app/src/main/python
    python -m pytest app/src/test/python

Every test runs against both CIF parsers MolCrysKit can use: the bundled
``compat`` parser (what the Android app runs, no pymatgen) and pymatgen's, when
installed. Real fixtures are looked up in ``upstream/`` next to the repo (or
``MATTERVIS_UPSTREAM``) and skipped when absent.
"""

import gzip
import json
import os
import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve()
sys.path.insert(0, str(HERE.parents[2] / "main" / "python"))

import bridge  # noqa: E402
import cif_validation  # noqa: E402
from cif_validation import CifValidationError, validate_cif  # noqa: E402

UPSTREAM = Path(os.environ.get("MATTERVIS_UPSTREAM", HERE.parents[4].parent / "upstream"))

CELL = """data_t
_cell_length_a 10.0
_cell_length_b 11.0
_cell_length_c 12.0
_cell_angle_alpha 90
_cell_angle_beta 100.5(2)
_cell_angle_gamma 90
"""
LOOP = """loop_
_atom_site_label
_atom_site_type_symbol
_atom_site_fract_x
_atom_site_fract_y
_atom_site_fract_z
C1 C 0.1 0.2 0.3
O1 O 0.4(1) -0.5 1.25e-1
"""


@pytest.fixture(params=["compat", "pymatgen"])
def parser(request, monkeypatch):
    import molcrys_kit.io.cif as mk

    if request.param == "compat":
        from molcrys_kit.compat.cifparse import CifParser

        monkeypatch.setattr(mk, "CifParser", CifParser)
    else:
        pytest.importorskip("pymatgen")
    return request.param


def write(tmp_path, text, name="x.cif"):
    path = tmp_path / name
    path.write_text(text, encoding="utf-8")
    return path


def rejected(tmp_path, text, match):
    # pymatgen's parser may itself refuse a truncated loop (any message); the
    # compat parser used on Android reaches the specific checks.
    with pytest.raises(CifValidationError, match=f"(?:{match})|could not be parsed"):
        validate_cif(write(tmp_path, text))


# --- the exact reproduced fixture and truncation shapes ---------------------

def test_exact_truncated_fixture(tmp_path, parser):
    text = "data_broken\nloop_\n_atom_site_label\n_atom_site_fract_x\nC1\n"
    rejected(tmp_path, text, "fract_y")


def test_truncated_fixture_through_bridge_returns_error_json_and_no_structure(tmp_path, parser):
    path = write(tmp_path, "data_broken\nloop_\n_atom_site_label\n_atom_site_fract_x\nC1\n")
    for fn in (bridge.analyze, bridge.commit_major, bridge.commit_major_with_cif):
        out = json.loads(fn(str(path)))
        assert set(out) == {"error"}, fn.__name__
        assert out["error"].startswith("Invalid CIF:") or "not available" in out["error"]
    out = json.loads(bridge.show_group(str(path), "1"))
    assert set(out) == {"error"}


def test_incomplete_last_row(tmp_path, parser):
    text = CELL + LOOP + "N1 N 0.7 0.8\n"
    rejected(tmp_path, text, "truncated or inconsistent")


def test_loop_with_fewer_rows_in_a_later_column(tmp_path, parser):
    text = CELL + """loop_
_atom_site_label
_atom_site_fract_x
_atom_site_fract_y
_atom_site_fract_z
_atom_site_occupancy
C1 0.1 0.2 0.3
"""
    rejected(tmp_path, text, "truncated or inconsistent|occupancy")


def test_label_loop_without_rows(tmp_path, parser):
    rejected(tmp_path, CELL + "loop_\n_atom_site_label\n_atom_site_fract_x\n", "no rows|fract|missing")


def test_no_data_block_and_no_atoms(tmp_path, parser):
    rejected(tmp_path, "# only a comment\n", "no CIF data block")
    rejected(tmp_path, CELL, "No atom sites")


# --- coordinates ------------------------------------------------------------

@pytest.mark.parametrize("bad", ["abc", "?", ".", "nan", "inf", "1.2.3", "0.5)", "(3)"])
def test_unusable_coordinate_values(tmp_path, parser, bad):
    text = CELL + LOOP.replace("0.2 0.3", f"{bad} 0.3", 1)
    rejected(tmp_path, text, "C1")


def test_missing_single_coordinate_column_and_unknown_tag(tmp_path, parser):
    text = CELL + LOOP.replace("_atom_site_fract_z\n", "_atom_site_fract_zz\n")
    rejected(tmp_path, text, "fract_z")


def test_cartesian_only_is_reported_not_placed_at_origin(tmp_path, parser):
    text = CELL + """loop_
_atom_site_label
_atom_site_Cartn_x
_atom_site_Cartn_y
_atom_site_Cartn_z
C1 1.0 2.0 3.0
"""
    rejected(tmp_path, text, "Cartesian")


# --- cell -------------------------------------------------------------------

def test_missing_cell_lengths_are_not_defaulted_to_ten(tmp_path, parser):
    rejected(tmp_path, "data_t\n" + LOOP, "_cell_length_a")
    rejected(tmp_path, CELL.replace("_cell_length_c 12.0\n", "") + LOOP, "_cell_length_c")


@pytest.mark.parametrize("line,match", [
    ("_cell_length_a 0", "positive"),
    ("_cell_length_a -3", "positive"),
    ("_cell_length_a ?", "not a number"),
    ("_cell_length_a ten", "not a number"),
    ("_cell_angle_alpha 0", "between 0 and 180"),
    ("_cell_angle_gamma 180", "between 0 and 180"),
    ("_cell_angle_beta junk", "not a number"),
])
def test_unusable_cell_values(tmp_path, parser, line, match):
    tag = line.split()[0]
    text = "\n".join(l for l in CELL.splitlines() if not l.startswith(tag)) + "\n" + line + "\n" + LOOP
    rejected(tmp_path, text, match)


def test_degenerate_angles_zero_volume(tmp_path, parser):
    text = CELL.replace("_cell_angle_alpha 90", "_cell_angle_alpha 120").replace(
        "100.5(2)", "120").replace("_cell_angle_gamma 90", "_cell_angle_gamma 120")
    rejected(tmp_path, text + LOOP, "zero volume")


# --- valid syntax must keep passing -----------------------------------------

def test_basic_valid_with_uncertainty_exponent_negative(tmp_path, parser):
    validate_cif(write(tmp_path, CELL + LOOP))


def test_missing_angles_use_the_cif_default_of_90(tmp_path, parser):
    text = "data_t\n_cell_length_a 5\n_cell_length_b 6\n_cell_length_c 7\n" + LOOP
    validate_cif(write(tmp_path, text))


def test_column_order_comments_quotes_and_multiline(tmp_path, parser):
    text = """# header comment
data_'weird name'
_publ_section_title
;
 Multi-line title with _atom_site_label and loop_ words
 and a # that is not a comment
;
_chemical_name_common 'it''s a "test"'  # trailing comment
_cell_length_c 12.0
_cell_length_b 11.0(1)
_cell_length_a 10.0
_cell_angle_alpha 90 _cell_angle_beta 90 _cell_angle_gamma 90
loop_
 _atom_site_fract_z
 _atom_site_fract_y
 _atom_site_label
 _atom_site_fract_x
 _atom_site_U_iso_or_equiv
 _atom_site_occupancy
 _atom_site_disorder_group
  0.3  0.2  'C 1'  0.1(2)  0.025  1  .
  0.4  0.5  "O#2"  .5      ?      0.5(1) 1
;
N3
;
"""
    # The last row is deliberately incomplete via a text field: must be rejected,
    # then the same file without it must pass.
    rejected(tmp_path, text, "truncated or inconsistent|not a number|unknown")
    validate_cif(write(tmp_path, text.rsplit(";\nN3\n;", 1)[0]))


def test_multiline_value_inside_atom_loop_counts_as_one_value(tmp_path, parser):
    text = CELL + """loop_
_atom_site_label
_atom_site_fract_x
_atom_site_fract_y
_atom_site_fract_z
_atom_site_refinement_flags
C1 0.1 0.2 0.3
;
multi
line
;
"""
    validate_cif(write(tmp_path, text))


def test_symmetry_operators_and_other_loops_do_not_interfere(tmp_path, parser):
    text = CELL + """_symmetry_space_group_name_H-M 'P 21/c'
loop_
_symmetry_equiv_pos_as_xyz
'x, y, z'
'-x, y+1/2, -z+1/2'
'-x, -y, -z'
'x, -y-1/2, z-1/2'
""" + LOOP + """loop_
_atom_site_aniso_label
_atom_site_aniso_U_11
C1 0.01
"""
    validate_cif(write(tmp_path, text))


def test_only_first_data_block_matters_like_molcryskit(tmp_path, parser):
    validate_cif(write(tmp_path, CELL + LOOP + "data_second\n_cell_length_a 1\n"))


def test_binary_and_missing_file(tmp_path, parser):
    binary = tmp_path / "b.cif"
    binary.write_bytes(b"data_x\n\xff\xfe\x00\x01")
    with pytest.raises(CifValidationError):
        validate_cif(binary)
    with pytest.raises(CifValidationError):
        validate_cif(tmp_path / "missing.cif")


def test_unterminated_constructs_do_not_hang(tmp_path, parser):
    for text in (CELL + "loop_\n_atom_site_label\n;\nunterminated", CELL + "loop_\n", CELL + "_x 'open",
                 "data_a\nloop_\n" + "_t\n" * 1000):
        try:
            validate_cif(write(tmp_path, text))
        except CifValidationError:
            pass


def test_large_valid_loop_is_fast(tmp_path, parser):
    rows = "".join(f"C{i} {i % 100 / 100:.3f} 0.5 0.25\n" for i in range(50000))
    text = CELL + "loop_\n_atom_site_label\n_atom_site_fract_x\n_atom_site_fract_y\n_atom_site_fract_z\n" + rows
    validate_cif(write(tmp_path, text))


class _CountingList(list):
    """List that records whole-column iteration/copies (list(x), iter(x))."""

    def __init__(self, *args):
        super().__init__(*args)
        self.iterations = 0

    def __iter__(self):
        self.iterations += 1
        return super().__iter__()


def _column_iterations(monkeypatch, rows):
    block = {
        "_cell_length_a": ["10"], "_cell_length_b": ["10"], "_cell_length_c": ["10"],
        "_atom_site_label": _CountingList(f"C{i}" for i in range(rows)),
        "_atom_site_fract_x": _CountingList("0.1" for _ in range(rows)),
        "_atom_site_fract_y": _CountingList("0.2" for _ in range(rows)),
        "_atom_site_fract_z": _CountingList("0.3" for _ in range(rows)),
        "_atom_site_occupancy": _CountingList("1" for _ in range(rows)),
    }
    snapshot = {k: list(v) for k, v in block.items()}
    monkeypatch.setattr(cif_validation, "_parse", lambda path: {"data_t": block})
    validate_cif("unused.cif")
    assert {k: list(v) for k, v in block.items()} == snapshot  # input not mutated
    return {k: v.iterations for k, v in block.items() if isinstance(v, _CountingList)}


def test_columns_are_not_copied_per_row(monkeypatch):
    # Whole-column traversals must be a small constant independent of row count
    # (a per-row list(column) copy would make this grow with the number of rows).
    small = _column_iterations(monkeypatch, 50)
    large = _column_iterations(monkeypatch, 5000)
    # (The helper's own snapshot/compare adds a fixed 2 iterations per column.)
    assert small == large
    assert all(n <= 4 for n in large.values()), large


# --- real structures --------------------------------------------------------

REAL = {
    "DAP-4": UPSTREAM / "MatterVis" / "scripts" / "data" / "DAP-4.cif",
    "DAP-4-molcryskit": UPSTREAM / "MolCrysKit" / "examples" / "DAP-4.cif",
    "ZIF-4": UPSTREAM / "MolCrysKit" / "examples" / "ZIF-4.cif",
}


@pytest.mark.parametrize("name", sorted(REAL))
def test_real_structures_still_load_and_gzip_content_is_equivalent(tmp_path, parser, name):
    src = REAL[name]
    if not src.exists():
        pytest.skip(f"{src} not available")
    validate_cif(src)
    # Kotlin gunzips before Python sees the file; the plain copy must pass identically.
    plain = tmp_path / "from-gz.cif"
    plain.write_bytes(gzip.decompress(gzip.compress(src.read_bytes())))
    validate_cif(plain)


@pytest.mark.parametrize("name", sorted(REAL))
def test_real_structure_truncations_are_rejected(tmp_path, parser, name):
    src = REAL[name]
    if not src.exists():
        pytest.skip(f"{src} not available")
    lines = src.read_text(encoding="utf-8").splitlines(keepends=True)
    start = next(i for i, l in enumerate(lines) if l.strip().lower() == "_atom_site_label")
    loop_start = start
    while lines[loop_start - 1].strip().startswith("_") or lines[loop_start - 1].strip().lower() == "loop_":
        loop_start -= 1
    tags = []
    i = start
    while lines[i].strip().startswith("_"):
        tags.append(lines[i])
        i += 1
    # Remove a trailing token from the last atom row of the loop (incomplete row).
    end = i
    while end < len(lines) and lines[end].strip() and not lines[end].lstrip().startswith(("_", "loop_", "#")):
        end += 1
    last = end - 1
    cut = lines[:last] + [" ".join(lines[last].split()[:-1]) + "\n"] + lines[end:]
    with pytest.raises(CifValidationError):
        validate_cif(write(tmp_path, "".join(cut), "cut.cif"))
    # Dropping the cell lengths must also be reported, never defaulted.
    nocell = [l for l in lines if not l.lstrip().lower().startswith("_cell_length_a")]
    with pytest.raises(CifValidationError, match="_cell_length_a"):
        validate_cif(write(tmp_path, "".join(nocell), "nocell.cif"))


def test_validation_does_not_change_molcryskit_snapshot_for_valid_file(tmp_path, parser):
    mv = pytest.importorskip("mat_viewer.phone")
    src = REAL["ZIF-4"]
    if not src.exists():
        pytest.skip("ZIF-4 not available")
    expected = mv.analyze_cif(str(src))
    got = json.loads(bridge.analyze(str(src)))
    assert got == json.loads(json.dumps(expected))
    assert len(got["sites"]) > 0



P1_OCC_ABOVE_ONE = """data_occ
_symmetry_space_group_name_H-M 'P 1'
_cell_length_a 10.0
_cell_length_b 10.0
_cell_length_c 10.0
_cell_angle_alpha 90
_cell_angle_beta 90
_cell_angle_gamma 90
loop_
_atom_site_label
_atom_site_type_symbol
_atom_site_fract_x
_atom_site_fract_y
_atom_site_fract_z
_atom_site_occupancy
C1 C 0.1 0.2 0.3 1.02(1)
"""


def test_occupancy_above_one_within_uncertainty_is_accepted_and_reported_unclamped(tmp_path, parser):
    path = write(tmp_path, P1_OCC_ABOVE_ONE)
    validate_cif(path)  # IUCr allows 1.02(1); the validator must not reject it
    mv = pytest.importorskip("mat_viewer.phone")
    snap = json.loads(bridge.analyze(str(path)))
    assert "error" not in snap
    assert snap["sites"][0]["occupancy"] == pytest.approx(1.02)
    assert json.loads(json.dumps(mv.analyze_cif(str(path))))["sites"][0]["occupancy"] == pytest.approx(1.02)
