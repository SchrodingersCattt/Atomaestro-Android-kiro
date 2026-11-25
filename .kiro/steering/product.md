# MatterVis Android - Product Analysis

## Analysis
The Analysis component handles CIF file processing and disorder detection. It calls `mat_viewer.phone.analyze_cif()` to parse the Crystallographic Information File, extract atomic positions, site occupancies, and identify disorder groups. The analysis returns a structured representation of the crystal structure including visible atoms, bonds, and disorder group assignments.

## Display
The Display component renders the 3D atomic structure visualization. It only changes visibility settings based on disorder groups and sets alpha (transparency) values from site occupancy. Occupancy determines atom opacity: fully occupied sites (1.0) are fully opaque, while partially occupied sites are transparent. The phone does not use CPU rasterization - rendering is GPU-accelerated through Android's Canvas and OpenGL infrastructure. Bonds are drawn as lines connecting visible atomic sites.

## Operate
The Operate component generates several ordered candidate structures from the loaded CIF. It calls `mat_viewer.phone.generate_disorder_candidates` with MolCrysKit `enumerate` or `random` (an explicit seed is required for random) and lists the candidates in generation order, duplicates marked. The user explicitly previews a candidate (nothing is selected automatically) and exports one CIF or all candidates as a ZIP. The loaded source is never modified, and there is no fixed "Commit Major Component" action.