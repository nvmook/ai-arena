# AI Arena bundle (.arena)

A `.arena` file is a ZIP archive with only top-level files:

- `manifest.json` (optional): `{ "name": "My model pack" }`
- `model.gguf`, `model.pt`, `model.pth`, or `model.pte` (exactly one)
- `tools.json` (optional; uses `schemaVersion: 1`)

Example `tools.json` is in `../tools.json`. ZIP entry paths must be flat; directories,
unknown files, path traversal and multiple model files are rejected. Tool declarations
are allowlisted IDs, not executable scripts. Arbitrary Python code inside a bundle is
not executed.
