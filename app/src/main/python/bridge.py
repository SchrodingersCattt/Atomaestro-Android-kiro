import gc
import json
import re
import traceback
from pathlib import Path

import_error = ""
try:
    import mat_viewer.phone as mv
except ImportError as e:
    mv = None
    import_error = str(e)

from cif_validation import CifValidationError, validate_cif, validate_cif_text

try:
    from mat_viewer.phone import CandidateRequestError as _CandidateRequestError
    _CANDIDATE_REQUEST_ERRORS = (_CandidateRequestError,)
except ImportError:  # the pinned MatterVis predates the candidates API
    _CANDIDATE_REQUEST_ERRORS = ()


def _invalid(cif_path):
    "Return an error JSON string if the CIF is damaged, else None."
    try:
        validate_cif(cif_path)
    except CifValidationError as e:
        return json.dumps({"error": f"Invalid CIF: {e}"})
    return None


def _release():
    """Collect reference cycles left by one upstream call (graphs / molecule objects) before the next one.
    Best effort hygiene on a memory-constrained device; it does not replace the app's process-death recovery."""
    try:
        gc.collect()
    except Exception:
        pass


def analyze(cif_path: str) -> str:
    """Analyze CIF file and return structure data"""
    try:
        if mv is None:
            return json.dumps({"error": f"Python module not available: {import_error}"})
        
        invalid = _invalid(cif_path)
        if invalid is not None:
            return invalid
        result = mv.analyze_cif(cif_path)
        return json.dumps(result)
    except Exception as e:
        return json.dumps({"error": f"Analysis failed: {str(e)}"})
    finally:
        _release()


def show_group(cif_path: str, group: str) -> str:
    """Return the same snapshot with one disorder group isolated."""
    try:
        if mv is None:
            return json.dumps({"error": f"Python module not available: {import_error}"})

        invalid = _invalid(cif_path)
        if invalid is not None:
            return invalid
        snapshot = mv.analyze_cif(cif_path)
        if group in ("", "all", "None"):
            shown = mv.display(snapshot)
        else:
            shown = mv.display(snapshot, disorder_group=group)
        return json.dumps(shown)
    except Exception as e:
        return json.dumps({"error": f"Show group failed: {str(e)}"})


def commit_major(cif_path: str) -> str:
    """Commit major disorder component"""
    try:
        if mv is None:
            return json.dumps({"error": f"Python module not available: {import_error}"})
        
        invalid = _invalid(cif_path)
        if invalid is not None:
            return invalid
        result = mv.operate_commit_major(cif_path)
        return json.dumps(result)
    except Exception as e:
        return json.dumps({"error": f"Commit major failed: {str(e)}"})

def commit_major_with_cif(cif_path: str) -> str:
    """Commit the major disorder component and return the snapshot together with the CIF text.

    Relies on the upstream MatterVis API ``operate_commit_major_with_cif(path)`` which returns
    ``{"snapshot": <snapshot dict>, "cif": <complete CIF text>}`` from one committed state.
    The CIF is never synthesized here.
    """
    try:
        if mv is None:
            return json.dumps({"error": f"Python module not available: {import_error}"})

        api = getattr(mv, "operate_commit_major_with_cif", None)
        if api is None:
            return json.dumps({
                "error": "The installed MatterVis does not provide operate_commit_major_with_cif yet"
            })

        invalid = _invalid(cif_path)
        if invalid is not None:
            return invalid
        result = api(cif_path)
        if not isinstance(result, dict) or "snapshot" not in result or "cif" not in result:
            return json.dumps({"error": "Commit returned an unexpected result (need snapshot and cif)"})
        if not isinstance(result["snapshot"], dict):
            return json.dumps({"error": "Commit returned an invalid snapshot"})
        cif = result["cif"]
        if not isinstance(cif, str) or not cif.strip():
            return json.dumps({"error": "Commit returned no CIF text"})
        return json.dumps({"snapshot": result["snapshot"], "cif": cif}, allow_nan=False)
    except Exception as e:
        return json.dumps({"error": f"Commit major failed: {str(e)}"})
    finally:
        _release()


# ---------------------------------------------------------------------------------------------------------------
# Operate: ordered disorder candidates (MolCrysKit enumerate / random through mat_viewer.phone)
# ---------------------------------------------------------------------------------------------------------------

BRIDGE_CANDIDATES_SCHEMA = 1
_CANDIDATE_ID = re.compile(r"candidate-[0-9]{3,6}")
_MAX_NAME = 128


class _CandidateError(Exception):
    """A generation failure with a machine-readable ``code`` (unavailable, invalid_cif, invalid_request, limit, failed)."""

    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


def _error(code, message, cif_path=None, name=None):
    if cif_path is not None:
        message = _scrub_text(message, cif_path, name or "structure.cif")
    return json.dumps({"error": message, "code": code})


def _path_variants(path):
    text = str(path)
    return {text, text.replace("\\", "/"), text.replace("/", "\\")}


def _scrub_text(text, cif_path, name):
    """Replace the private path of the analysed copy (and its folder) in *text*; everything else is kept verbatim."""
    if not isinstance(text, str) or not text:
        return text
    path = str(cif_path)
    for variant in sorted(_path_variants(path), key=len, reverse=True):
        if variant and variant in text:
            text = text.replace(variant, name)
    parent = str(Path(path).parent)
    if parent not in ("", ".", "/", "\\"):
        for variant in sorted(_path_variants(parent), key=len, reverse=True):
            if len(variant) > 1 and variant in text:
                text = text.replace(variant, "<private cache>")
    base = Path(path).name
    if len(base) >= 4 and base != name and base in text:
        text = text.replace(base, name)
    return text


def _scrub_value(value, cif_path, name):
    """Deep copy of a JSON-like value with :func:`_scrub_text` applied to every string (keys are left alone)."""
    if isinstance(value, str):
        return _scrub_text(value, cif_path, name)
    if isinstance(value, list):
        return [_scrub_value(v, cif_path, name) for v in value]
    if isinstance(value, dict):
        return {k: _scrub_value(v, cif_path, name) for k, v in value.items()}
    return value


def _safe_name(source_name, cif_path):
    """Base name only, without any directory: provenance must not carry private cache paths."""
    raw = source_name if source_name else Path(str(cif_path)).name
    name = str(raw).replace("\\", "/").rsplit("/", 1)[-1].strip()
    name = "".join(ch for ch in name if ch.isprintable())[:_MAX_NAME]
    return name or "structure.cif"


def _classify(exc):
    text = str(exc)
    lowered = text.lower()
    if "limit" in lowered or "above" in lowered or "exceeds" in lowered:
        return "limit"
    return "invalid_request"


def _check_candidate(index, candidate, name):
    cid = candidate.get("candidate_id") if isinstance(candidate, dict) else None
    if not isinstance(cid, str) or not _CANDIDATE_ID.fullmatch(cid):
        raise _CandidateError("failed", f"Candidate {index + 1} has an invalid id")
    snapshot, cif = candidate.get("snapshot"), candidate.get("cif")
    if not isinstance(snapshot, dict) or not isinstance(snapshot.get("sites"), list):
        raise _CandidateError("failed", f"{cid} has an invalid snapshot")
    if not isinstance(cif, str) or not cif.strip():
        raise _CandidateError("failed", f"{cid} has no CIF text")
    try:
        atoms = validate_cif_text(cif)
    except CifValidationError as exc:
        raise _CandidateError("invalid_cif", f"{cid} produced an invalid CIF: {exc}") from exc
    if atoms != len(snapshot["sites"]):
        raise _CandidateError(
            "failed", f"{cid} is inconsistent: its CIF has {atoms} atoms but its snapshot has {len(snapshot['sites'])}"
        )
    snapshot["source"] = name  # never the private cache path


def generate_candidates(
    cif_path: str,
    source_name=None,
    method: str = "enumerate",
    count: int = 1,
    seed=None,
    coupled: bool = False,
    independent_assemblies: bool = False,
    max_candidates: int = 16,
    max_source_bytes: int = 8 * 1024 * 1024,
    max_payload_bytes: int = 8 * 1024 * 1024,
) -> str:
    """Generate ordered disorder candidates (all of them) with MolCrysKit ``enumerate`` / ``random``.

    Calls ``mat_viewer.phone.generate_disorder_candidates`` exactly once and returns its schema-1 result as JSON with
    two bridge changes: ``source.path`` is replaced by ``source.name`` (a base name) and ``options`` records the
    bounds used. Nothing is truncated, deduplicated, padded or selected here, and the legacy optimal/major path is
    never used. The call is synchronous and cannot be interrupted once the solver runs. Errors are returned as
    ``{"error": text, "code": ...}``; the source file is only read.
    """
    try:
        if mv is None:
            raise _CandidateError("unavailable", f"Python module not available: {import_error}")
        api = getattr(mv, "generate_disorder_candidates", None)
        if api is None:
            raise _CandidateError(
                "unavailable", "The installed MatterVis does not provide generate_disorder_candidates yet"
            )
        invalid = _invalid(cif_path)
        if invalid is not None:
            raise _CandidateError("invalid_cif", json.loads(invalid)["error"])

        name = _safe_name(source_name, cif_path)
        try:
            result = api(
                cif_path,
                method=method,
                count=count,
                seed=seed,
                coupled=coupled,
                independent_assemblies=independent_assemblies,
                max_candidates=max_candidates,
                max_payload_bytes=max_payload_bytes,
                max_source_bytes=max_source_bytes,
            )
        except _CANDIDATE_REQUEST_ERRORS as exc:
            raise _CandidateError(_classify(exc), str(exc)) from exc

        if not isinstance(result, dict) or result.get("schema_version") != 1:
            raise _CandidateError("failed", "Candidate generation returned an unexpected result")
        candidates = result.get("candidates")
        if not isinstance(candidates, list) or not candidates:
            raise _CandidateError("failed", "Candidate generation returned no candidates")
        if result.get("actual_count") != len(candidates) or len(candidates) > count:
            raise _CandidateError("failed", "Candidate generation returned an inconsistent candidate count")
        ids = set()
        for index, candidate in enumerate(candidates):
            _check_candidate(index, candidate, name)
            if candidate["candidate_id"] in ids:
                raise _CandidateError("failed", f"Duplicate candidate id {candidate['candidate_id']}")
            ids.add(candidate["candidate_id"])
        source = result.get("source") or {}
        result["source"] = {"name": name, "sha256": source.get("sha256"), "bytes": source.get("bytes")}
        # Warnings (MolCrysKit's text is otherwise kept verbatim) and the small per-candidate metadata must not carry
        # the private cache path. The large "cif" / "snapshot" payloads are not copied or rewritten.
        if "warnings" in result:
            result["warnings"] = _scrub_value(result["warnings"], cif_path, name)
        for candidate in candidates:
            for key in [k for k in candidate if k not in ("cif", "snapshot")]:
                candidate[key] = _scrub_value(candidate[key], cif_path, name)
        result["options"] = {
            "max_candidates": max_candidates,
            "max_source_bytes": max_source_bytes,
            "max_payload_bytes": max_payload_bytes,
        }
        result["bridge_schema"] = BRIDGE_CANDIDATES_SCHEMA
        return json.dumps(result, allow_nan=False, ensure_ascii=False)
    except _CandidateError as exc:
        return _error(exc.code, str(exc), cif_path, _safe_name(source_name, cif_path))
    except Exception as exc:  # noqa: BLE001 - reported to the user, never raised across the bridge
        return _error("failed", f"Candidate generation failed: {exc}", cif_path, _safe_name(source_name, cif_path))
    finally:
        _release()
