# CIF Disorder Visualization Requirements

## Functional Requirements

### 1. System File Picker
- App must launch Android's `ACTION_OPEN_DOCUMENT` intent for file selection
- Support CIF file format (.cif, .cif.gz extensions)
- File picker must work with system storage providers (Documents, Downloads, etc.)

### 2. Error Handling
- Invalid CIF files must display a text error message in a TextView
- Parsing errors must be caught and shown to user
- Network/connection errors for dependencies must be handled gracefully

### 3. Occupancy Alpha Visualization
- Atomic sites must be drawn with transparency (alpha) based on occupancy
- Occupancy range: 0.0 (fully transparent) to 1.0 (fully opaque)
- No CPU rasterization - use GPU rendering

### 4. Disorder Group Isolation
- Must isolate and visualize a single disorder group at a time
- Groups identified by Python analysis (group "1", group "2", etc.)
- "Show all" button to display all atoms regardless of group
- "Show group X" buttons to isolate specific groups

### 5. Commit Major Component
- "Commit major" button to permanently select the dominant disorder group
- Operation modifies the displayed structure to show only major component
- Minor disorder groups are hidden after commit

## User Interface Components

### Required UI Elements:
1. Open CIF button - launches file picker
2. Show group 1 button - isolates first disorder group  
3. Show all button - displays all atoms
4. Commit major button - commits dominant disorder group
5. Error TextView - displays parsing or processing errors
6. 3D visualization View - custom view for atomic structure display

## Technical Constraints

### Android Requirements:
- Minimum SDK: 24 (Android 7.0 Nougat)
- No WebView usage
- Custom View for 3D rendering using Canvas
- GPU-accelerated drawing only

### Python Integration:
- Chaquopy 16 or 17 for Python on Android
- Python bridge functions: `analyze(path)`, `show_group(path, group)`, `commit_major(path)`
- Error wrapping: all functions return JSON with `{"error": "..."}` on exception
- No local fallback parsing - must use Python bridge

### 3D Visualization:
- Dragging rotates camera/view
- Atoms drawn as circles with occupancy-based alpha
- Bonds drawn as lines between visible sites
- Rotation uses touch gesture detection