# MatterVis Android

Kiroween 2026 Frankenstein entry. Open a CIF from the system file picker, rotate a ball-and-stick view whose atom opacity is the crystallographic occupancy, and commit the major disorder component.

MatterVis and MolCrysKit are imported from the git commits in `requirements.txt`. This repository does not contain their source.

```bash
python -m pip install -r requirements.txt
```

## Running Unit Tests

To run the pure Kotlin unit tests for snapshot rules:

```bash
./gradlew test
```

The tests verify:
- Alpha is the site occupancy, scaled to 0–255
- Group "1" visibility hides group "2"
- All rules work without requiring a device or Python
