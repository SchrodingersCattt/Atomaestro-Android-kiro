"""Desktop tests for ``validate_cif_text`` (in-memory candidate validation). Not run by Gradle.

They need MolCrysKit on ``PYTHONPATH`` (see test_cif_validation.py); they do not need MatterVis.

    set PYTHONPATH=<upstream>/MolCrysKit;app/src/main/python
    python -m pytest app/src/test/python/test_candidate_validation.py

The contract: a CIF *string* is validated by MolCrysKit's own ``_pymatgen_cif_parser(cif_text=...)`` exactly once,
without writing any file, and gives the same verdict (same message, same atom count) as the same bytes written to a
file and checked by ``validate_cif``.
"""

import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "main" / "python"))

pytest.importorskip("molcrys_kit")

import cif_validation  # noqa: E402
from cif_validation import CifValidationError, _as_list, _parse, validate_cif, validate_cif_text  # noqa: E402

CELL = """_cell_length_a 10
_cell_length_b 10
_cell_length_c 10
_cell_angle_alpha 90
_cell_angle_beta 90
_cell_angle_gamma 90
"""

LOOP_HEAD = """loop_
_atom_site_label
_atom_site_type_symbol
_atom_site_fract_x
_atom_site_fract_y
_atom_site_fract_z
_atom_site_occupancy
"""

# Water-like O1 with two hydrogens: small, chemically meaningful, valid.
VALID = "data_water\n" + CELL + LOOP_HEAD + "O1 O 0.5 0.5 0.5 1.0\nH1 H 0.58 0.5 0.5 1.0\nH2 H 0.48 0.577 0.5 1.0\n"


def file_verdict(tmp_path, text):
    path = tmp_path / "x.cif"
    path.write_bytes(text.encode("utf-8"))  # bytes exactly as given (no newline translation on write)
    try:
        validate_cif(path)
    except CifValidationError as exc:
        return ("error", str(exc))
    block = {str(k).lower(): v for k, v in next(iter(_parse(path).values())).items()}
    return ("ok", len(_as_list(block["_atom_site_label"])))


def text_verdict(text):
    try:
        return ("ok", validate_cif_text(text))
    except CifValidationError as exc:
        return ("error", str(exc))


CORPUS = {
    "valid": VALID,
    "crlf": VALID.replace("\n", "\r\n"),
    "lone_cr": VALID.replace("\n", "\r"),
    "mixed_endings": VALID.replace("\n", "\r\n", 3),
    "no_trailing_newline": VALID.rstrip("\n"),
    "uncertainty_and_exponent": VALID.replace("0.58 0.5", "0.5800(5) 5.0e-1"),
    "comments": "# header\n" + VALID.replace("H2 H 0.48 0.577 0.5 1.0", "H2 H 0.48 0.577 0.5 1.0 # tail"),
    "quoted_label_with_space": VALID.replace("O1 O 0.5", "'O 1' O 0.5"),
    "doubled_quote_in_label": VALID.replace("H1 H", "'H''1' H"),
    "double_quoted": VALID.replace("H2 H", '"H 2" H'),
    "semicolon_field_before_loop": "data_water\n_publ_section_title\n;\nA title; with ; semicolons and 'quotes'\n;\n" + CELL + LOOP_HEAD
    + "O1 O 0.5 0.5 0.5 1.0\nH1 H 0.58 0.5 0.5 1.0\n",
    "semicolon_field_crlf": "data_water\r\n_publ_section_title\r\n;\r\nA title\r\n;\r\n" + CELL.replace("\n", "\r\n")
    + LOOP_HEAD.replace("\n", "\r\n") + "O1 O 0.5 0.5 0.5 1.0\r\nH1 H 0.58 0.5 0.5 1.0\r\n",
    "semicolon_not_at_line_start": VALID.replace("O1 O", "O1 ;x O"),
    "unterminated_semicolon_field": "data_water\n_publ_section_title\n;\nnever closed\n" + CELL,
    "two_blocks_first_used": VALID + "data_second\n_cell_length_a 1\n",
    "second_block_bad_first_good": VALID + "data_second\n_cell_length_a -1\n",
    "leading_bom": "\ufeff" + VALID,
    "empty": "",
    "no_data_block": CELL,
    "missing_cell": "data_x\n" + LOOP_HEAD + "O1 O 0.5 0.5 0.5 1.0\n",
    "negative_cell_length": VALID.replace("_cell_length_a 10", "_cell_length_a -10"),
    "bad_angle": VALID.replace("_cell_angle_beta 90", "_cell_angle_beta 180"),
    "cartesian_only": "data_x\n" + CELL + "loop_\n_atom_site_label\n_atom_site_Cartn_x\n_atom_site_Cartn_y\n_atom_site_Cartn_z\nO1 1 2 3\n",
    "unknown_coordinate": VALID.replace("0.58 0.5 0.5", "? 0.5 0.5"),
    "unreadable_coordinate": VALID.replace("0.58 0.5 0.5", "abc 0.5 0.5"),
    "negative_occupancy": VALID.replace("H1 H 0.58 0.5 0.5 1.0", "H1 H 0.58 0.5 0.5 -0.1"),
    "unknown_occupancy": VALID.replace("H1 H 0.58 0.5 0.5 1.0", "H1 H 0.58 0.5 0.5 ?"),
    "truncated_loop": "data_x\n" + CELL + LOOP_HEAD + "O1 O 0.5 0.5 0.5 1.0\nH1 H 0.58 0.5\n",
    "short_occupancy_loop": "data_x\n" + CELL
    + "loop_\n_atom_site_label\n_atom_site_fract_x\n_atom_site_fract_y\n_atom_site_fract_z\nO1 0.5 0.5 0.5\nH1 0.58 0.5 0.5\n"
    + "loop_\n_atom_site_occupancy\n1.0\n",
    "loop_without_tags": "data_x\nloop_\nO1 O 0.5\n" + CELL,
    "no_atom_rows": "data_x\n" + CELL + LOOP_HEAD,
}


@pytest.mark.parametrize("name", sorted(CORPUS))
def test_text_gives_the_same_verdict_as_the_same_bytes_in_a_file(tmp_path, name):
    text = CORPUS[name]
    assert text_verdict(text) == file_verdict(tmp_path, text), name


def test_the_corpus_covers_both_outcomes():
    verdicts = {name: text_verdict(text)[0] for name, text in CORPUS.items()}
    assert verdicts["valid"] == "ok" and verdicts["crlf"] == "ok" and verdicts["lone_cr"] == "ok"
    assert verdicts["semicolon_field_before_loop"] == "ok" and verdicts["quoted_label_with_space"] == "ok"
    assert verdicts["two_blocks_first_used"] == "ok" and verdicts["second_block_bad_first_good"] == "ok"
    assert verdicts["missing_cell"] == "error" and verdicts["cartesian_only"] == "error"
    assert verdicts["truncated_loop"] == "error" and verdicts["loop_without_tags"] == "error"
    assert verdicts["empty"] == "error" and verdicts["unknown_coordinate"] == "error"


def test_atom_counts_and_line_endings_do_not_matter():
    assert validate_cif_text(VALID) == 3
    assert validate_cif_text(VALID.replace("\n", "\r\n")) == 3
    assert validate_cif_text(VALID.replace("\n", "\r")) == 3
    assert validate_cif_text(CORPUS["semicolon_field_before_loop"]) == 2
    assert validate_cif_text(CORPUS["semicolon_field_crlf"]) == 2
    assert validate_cif_text(CORPUS["two_blocks_first_used"]) == 3  # only the first data block counts


def test_the_error_messages_users_see_are_unchanged():
    with pytest.raises(CifValidationError, match="Missing unit cell: _cell_length_a"):
        validate_cif_text(CORPUS["missing_cell"])
    with pytest.raises(CifValidationError, match="Only Cartesian atom coordinates"):
        validate_cif_text(CORPUS["cartesian_only"])
    with pytest.raises(CifValidationError, match="truncated or inconsistent"):
        validate_cif_text(CORPUS["short_occupancy_loop"])
    with pytest.raises(CifValidationError, match="could not be parsed"):
        validate_cif_text(CORPUS["truncated_loop"])  # the parser itself rejects a ragged loop
    with pytest.raises(CifValidationError, match="no CIF data block"):
        validate_cif_text("")
    with pytest.raises(CifValidationError, match="could not be parsed"):
        validate_cif_text(CORPUS["loop_without_tags"])


def test_the_text_is_parsed_exactly_once_by_molcryskits_parser_with_cif_text(monkeypatch):
    calls = []
    real_factory = cif_validation._parser_factory()

    def make(*args, **kwargs):
        calls.append((args, kwargs))
        return real_factory(*args, **kwargs)

    monkeypatch.setattr(cif_validation, "_parser_factory", lambda: make)
    assert validate_cif_text(VALID) == 3
    assert len(calls) == 1
    args, kwargs = calls[0]
    assert args == () and set(kwargs) == {"cif_text"} and kwargs["cif_text"] == VALID  # LF text is passed unchanged


def test_the_parser_in_use_is_molcryskits_pymatgen_compatible_one():
    from molcrys_kit.io.cif import _pymatgen_cif_parser

    assert cif_validation._parser_factory() is _pymatgen_cif_parser


def test_no_file_or_temporary_directory_is_created(monkeypatch, tmp_path):
    import tempfile

    def boom(*args, **kwargs):
        raise AssertionError("validate_cif_text must not touch the file system")

    for name in ("mkdtemp", "mkstemp", "TemporaryDirectory", "NamedTemporaryFile", "TemporaryFile", "SpooledTemporaryFile"):
        monkeypatch.setattr(tempfile, name, boom)
    monkeypatch.chdir(tmp_path)
    assert validate_cif_text(VALID) == 3
    with pytest.raises(CifValidationError):
        validate_cif_text("data_x\n")
    assert list(tmp_path.iterdir()) == []


def test_text_that_a_file_could_not_hold_is_a_validation_error_not_a_crash():
    with pytest.raises(CifValidationError, match="not valid UTF-8"):
        validate_cif_text(VALID + "\ud800")  # lone surrogate: not encodable as UTF-8
    with pytest.raises(CifValidationError, match="not a string"):
        validate_cif_text(None)
    with pytest.raises(CifValidationError, match="not a string"):
        validate_cif_text(VALID.encode("utf-8"))


def test_non_ascii_labels_are_accepted_like_in_a_file(tmp_path):
    text = VALID.replace("O1 O", "Ö1 O")
    assert text_verdict(text) == file_verdict(tmp_path, text) == ("ok", 3)


def test_the_argument_is_not_modified_and_nothing_is_cached_between_calls():
    original = VALID.replace("\n", "\r\n")
    copy = str(original)
    assert validate_cif_text(original) == 3
    assert original == copy
    with pytest.raises(CifValidationError):
        validate_cif_text(CORPUS["missing_cell"])
    assert validate_cif_text(VALID) == 3


def test_a_missing_upstream_parser_falls_back_to_the_bundled_compat_parser(monkeypatch):
    import builtins

    real_import = builtins.__import__

    def refuse(name, *args, **kwargs):
        if name == "molcrys_kit.io.cif":
            raise ImportError("simulated layout change")
        return real_import(name, *args, **kwargs)

    monkeypatch.setattr(builtins, "__import__", refuse)
    assert validate_cif_text(VALID) == 3
    assert validate_cif_text(VALID.replace("\n", "\r\n")) == 3
