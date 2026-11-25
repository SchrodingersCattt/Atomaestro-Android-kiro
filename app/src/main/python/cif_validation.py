"""Mobile-side CIF sanity check run before MolCrysKit sees a file.

MolCrysKit's permissive reader fills in values it cannot find: a missing cell
becomes a 10 A cube and a missing or unreadable coordinate becomes (0, 0, 0).
On a phone that would show a made-up structure for a damaged CIF. This module
rejects such files with a useful message instead.

It reuses MolCrysKit's own CIF parser (same tokenizer, sanitising and first
data block selection as the reader), so quoting, multi-line fields, comments,
loop column order and ``1.234(5)`` uncertainty syntax behave exactly as they do
for the real read. It never edits the file and never changes what MolCrysKit
returns for a valid CIF.
"""

import math
import re

# CIF number: optional sign, decimal or integer, optional exponent, optional
# standard uncertainty in parentheses, e.g. 0.1234(5), -1.5e-3, .5, 12
_NUMBER = re.compile(
    r"[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?(?:\(\d+\))?"
)
_UNKNOWN = {".", "?"}

# Per-atom columns of the atom_site loop that MolCrysKit reads by row index.
# If one of these is shorter than the labels the loop was truncated.
_ROW_TAGS = (
    "_atom_site_type_symbol",
    "_atom_site_occupancy",
    "_atom_site_disorder_group",
    "_atom_site_disorder_assembly",
    "_atom_site_site_symmetry_order",
    "_atom_site_symmetry_multiplicity",
    "_atom_site_charge",
    "_atom_site_u_iso_or_equiv",
    "_atom_site_adp_type",
    "_atom_site_calc_flag",
)
_FRACT = ("_atom_site_fract_x", "_atom_site_fract_y", "_atom_site_fract_z")
_CARTN = ("_atom_site_cartn_x", "_atom_site_cartn_y", "_atom_site_cartn_z")
_LENGTHS = ("_cell_length_a", "_cell_length_b", "_cell_length_c")
_ANGLES = ("_cell_angle_alpha", "_cell_angle_beta", "_cell_angle_gamma")


class CifValidationError(ValueError):
    """The CIF is damaged or incomplete; the message is meant for the user."""


def _as_list(value):
    if value is None:
        return []
    if isinstance(value, (list, tuple)):
        return value  # read-only use; never copy (keeps per-row access O(1))
    return [value]


def _number(raw, what):
    text = str(raw).strip()
    if not _NUMBER.fullmatch(text):
        shown = text if len(text) <= 24 else text[:21] + "..."
        raise CifValidationError(f"{what} is not a number: {shown!r}")
    value = float(re.sub(r"\(\d+\)$", "", text))
    if not math.isfinite(value):
        raise CifValidationError(f"{what} is not a finite number")
    return value


def _parser_factory():
    try:
        from molcrys_kit.io.cif import _pymatgen_cif_parser as make_parser
    except ImportError:  # pragma: no cover - layout change upstream
        from molcrys_kit.compat.cifparse import CifParser

        def make_parser(file_path=None, *, cif_text=None, **kwargs):
            if cif_text is None:
                with open(file_path, encoding="utf-8") as handle:
                    cif_text = handle.read()
            return CifParser.from_str(cif_text)

    return make_parser


def _parse(path):
    make_parser = _parser_factory()
    try:
        return make_parser(str(path)).as_dict()
    except UnicodeDecodeError as exc:
        raise CifValidationError("The file is not a readable text CIF (not valid UTF-8)") from exc
    except OSError as exc:
        raise CifValidationError(f"The file could not be read: {exc}") from exc
    except CifValidationError:
        raise
    except Exception as exc:
        raise CifValidationError(f"The CIF could not be parsed: {exc}") from exc


def _check_cell(block):
    values = {}
    for tag in _LENGTHS:
        if tag not in block:
            raise CifValidationError(
                f"Missing unit cell: {tag} is required (a, b and c cell lengths)"
            )
        raw = _as_list(block[tag])
        if len(raw) != 1:
            raise CifValidationError(f"{tag} must have exactly one value")
        value = _number(raw[0], tag)
        if value <= 0:
            raise CifValidationError(f"{tag} must be positive, found {value:g}")
        values[tag] = value
    for tag in _ANGLES:
        if tag not in block:
            values[tag] = 90.0  # CIF core dictionary default
            continue
        raw = _as_list(block[tag])
        if len(raw) != 1:
            raise CifValidationError(f"{tag} must have exactly one value")
        value = _number(raw[0], tag)
        if not 0.0 < value < 180.0:
            raise CifValidationError(f"{tag} must be between 0 and 180 degrees, found {value:g}")
        values[tag] = value
    alpha, beta, gamma = (math.radians(values[t]) for t in _ANGLES)
    ca, cb, cg = math.cos(alpha), math.cos(beta), math.cos(gamma)
    volume_factor = 1.0 - ca * ca - cb * cb - cg * cg + 2.0 * ca * cb * cg
    if not volume_factor > 1e-9:
        raise CifValidationError("The unit cell angles do not describe a valid cell (zero volume)")


def _check_atoms(block):
    if "_atom_site_label" not in block:
        raise CifValidationError("No atom sites: _atom_site_label loop is missing")
    labels = _as_list(block["_atom_site_label"])
    count = len(labels)
    if count == 0:
        raise CifValidationError("No atom sites: the _atom_site_label loop has no rows")

    missing = [tag for tag in _FRACT if tag not in block]
    if missing:
        if all(tag in block for tag in _CARTN):
            raise CifValidationError(
                "Only Cartesian atom coordinates were found; fractional "
                "_atom_site_fract_x/y/z are required"
            )
        raise CifValidationError(
            "Atom coordinates are missing: " + ", ".join(missing) + " (the atom loop may be truncated)"
        )

    # Each relevant column is read once; rows then index it in O(1).
    columns = {tag: _as_list(block[tag]) for tag in _FRACT}
    for tag in tuple(t for t in _ROW_TAGS if t in block) + ("_atom_site_label",):
        columns[tag] = _as_list(block[tag])
    for tag, column in columns.items():
        have = len(column)
        if have != count:
            raise CifValidationError(
                f"The atom_site loop is truncated or inconsistent: {tag} has {have} "
                f"value(s) but there are {count} atom label(s)"
            )

    fract_columns = [(tag, columns[tag]) for tag in _FRACT]
    for row in range(count):
        name = str(labels[row])
        for tag, column in fract_columns:
            raw = column[row]
            if str(raw).strip() in _UNKNOWN:
                raise CifValidationError(f"Atom {name}: {tag} is unknown ('{str(raw).strip()}')")
            _number(raw, f"Atom {name}: {tag}")
    if "_atom_site_occupancy" in block:
        for row, raw in enumerate(columns["_atom_site_occupancy"]):
            if str(raw).strip() in _UNKNOWN:
                continue  # MolCrysKit treats unknown occupancy as 1
            value = _number(raw, f"Atom {labels[row]}: _atom_site_occupancy")
            if value < 0:
                raise CifValidationError(f"Atom {labels[row]}: _atom_site_occupancy is negative")


def _first_block_checked(blocks):
    """Run every check on the first data block (the one MolCrysKit reads) and return it with lower-case tags."""
    if not blocks:
        raise CifValidationError("The file contains no CIF data block (data_...)")
    block = {str(k).lower(): v for k, v in blocks[next(iter(blocks))].items()}
    _check_atoms(block)
    _check_cell(block)
    return block


def validate_cif(path):
    """Raise :class:`CifValidationError` unless the first data block is usable."""
    _first_block_checked(_parse(path))


def _parse_text(text):
    """Parse CIF *text* in memory with the same parser and error mapping as :func:`_parse`.

    Reading a file with ``open(..., encoding="utf-8")`` translates ``\\r\\n`` and lone ``\\r`` to ``\\n`` and
    rejects text that is not UTF-8; both are reproduced here so that a string behaves exactly like the same bytes
    written to a file (quoting, ``;`` text fields, comments and loops depend on line starts).
    """
    if not isinstance(text, str):
        raise CifValidationError("The CIF text is not a string")
    try:
        text.encode("utf-8")  # a file could not hold lone surrogates either
    except UnicodeEncodeError as exc:
        raise CifValidationError("The file is not a readable text CIF (not valid UTF-8)") from exc
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    make_parser = _parser_factory()
    try:
        return make_parser(cif_text=text).as_dict()
    except CifValidationError:
        raise
    except Exception as exc:
        raise CifValidationError(f"The CIF could not be parsed: {exc}") from exc


def validate_cif_text(text):
    """Validate CIF *text* (e.g. a generated candidate) and return its number of atom sites.

    Parsed once, in memory, by MolCrysKit's own ``_pymatgen_cif_parser(cif_text=...)`` and the same checks as
    :func:`validate_cif`; no file is written.
    """
    block = _first_block_checked(_parse_text(text))
    return len(_as_list(block["_atom_site_label"]))
