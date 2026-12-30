# AI Arena model packs and Python-style tools

## Supported import extensions

- `.gguf`: fully runnable with the pinned llama.cpp CPU backend.
- `.pt` / `.pth`: imported and classified as likely TorchScript or a generic PyTorch checkpoint. They are not run by the current GGUF backend.
- `.pte`: imported as an ExecuTorch artifact. Running it requires an ExecuTorch runtime integration plus a model-specific tokenizer and text-generation adapter.
- `.arena`: a ZIP-based package containing exactly one model and optional tool metadata.

## `.arena` layout

```text
Example.arena
├── manifest.json        # optional: {"name":"Example"}
├── model.gguf           # or model.pt / model.pth / model.pte (exactly one)
└── tools.json           # optional, allowlisted tool definitions and dictionary data
```

Entries must be at the archive root. Directories, traversal paths, unknown files, more than one model, and Python scripts are rejected. The importer has size and disk-space limits.

## Python-like model tools

A model can request tools by emitting a JSON object such as:

```json
{
  "tool": "calculator.evaluate",
  "arguments": { "expression": "19 * 23" }
}
```

AI Arena validates the tool ID against a built-in allowlist, validates the arguments and runs the corresponding Kotlin implementation. The current tool IDs are:

- `calculator.evaluate`: `+`, `-`, `*`, `/`, parentheses and decimal numbers.
- `dictionary.lookup`: reads bounded key/value entries from `tools.json`.

This produces the common dictionary/calculator experience without running arbitrary embedded Python. A `.py` file inside an `.arena` package is not executable and is rejected.

## Why a `.pt` is not automatically runnable

The suffix `.pt` does not uniquely identify a model runtime. It can name a TorchScript archive or a pickle-backed object/checkpoint/state dict. A state dict needs the original architecture; a TorchScript artifact needs its expected inputs/outputs; an LLM additionally needs tokenization and generation logic. AI Arena treats an imported `.pt` as untrusted bytes and never calls `torch.load` on it. Export a compatible artifact in a trusted conversion workflow (GGUF for llama.cpp, or `.pte` for ExecuTorch), then add the required model adapter before benchmarking.
