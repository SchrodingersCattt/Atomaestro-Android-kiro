# MatterVis Android - Product Analysis

## Analysis
The Analysis component handles CIF file processing and disorder detection. It calls `mat_viewer.phone.analyze_cif()` to parse the Crystallographic Information File, extract atomic positions, site occupancies, and identify disorder groups. The analysis returns a structured representation of the crystal structure including visible atoms, bonds, and disorder group assignments.

## Display
The Display component renders the 3D atomic structure visualization. It only changes visibility settings based on disorder groups and sets alpha (transparency) values from site occupancy. Occupancy determines atom opacity: fully occupied sites (1.0) are fully opaque, while partially occupied sites are transparent. The phone does not use CPU rasterization - rendering is GPU-accelerated through Android's Canvas and OpenGL infrastructure. Bonds are drawn as lines connecting visible atomic sites.

## Operate
The Operate component provides user interaction capabilities for managing disorder. It calls `mat_viewer.phone.operate_commit_major()` to isolate and commit the major disorder component. This operation permanently selects the most populated disorder group while hiding alternative positions. The operation modifies the CIF representation to focus on the dominant structural component for further analysis or visualization.