import json
import traceback
from pathlib import Path

try:
    import mat_viewer.phone as mv
except ImportError as e:
    mv = None
    import_error = str(e)


def analyze(cif_path: str) -> str:
    """Analyze CIF file and return structure data"""
    try:
        if mv is None:
            return json.dumps({"error": f"Python module not available: {import_error}"})
        
        result = mv.analyze_cif(cif_path)
        return json.dumps(result)
    except Exception as e:
        return json.dumps({"error": f"Analysis failed: {str(e)}"})


def show_group(cif_path: str, group: str) -> str:
    """Return the same snapshot with one disorder group isolated."""
    try:
        if mv is None:
            return json.dumps({"error": f"Python module not available: {import_error}"})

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
        
        result = mv.operate_commit_major(cif_path)
        return json.dumps(result)
    except Exception as e:
        return json.dumps({"error": f"Commit major failed: {str(e)}"})