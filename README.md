# AI Arena

AI Arena is an Android 8.0+ local model benchmark app. The UI uses Jetpack Compose and Material 3 dynamic colors on Android 12+ (fallback Material palettes on Android 8–11). The inference core is C++20 and the GGUF backend uses a pinned llama.cpp revision.

## Current implementation

- Import two models through Android Storage Access Framework and copy them into app-private storage.
- Recognize `.gguf`, `.pt`, `.pth`, `.pte`, and `.arena` bundles.
- Run two GGUF models sequentially through llama.cpp to reduce peak RAM use.
- Choose ten benchmark languages and six suites: reasoning, math, knowledge, coding, multilingual and tool use.
- Remember selected model files and the tool manifest across app restarts using app-private metadata.
- Measure prompt token count, generated token count, time-to-first-token (TTFT), generation time, tokens/sec, model load time and sampled process PSS (including native memory).
- Use deterministic greedy decoding for repeatability; correctness checks are task-specific and do not use another LLM as judge.
- Import a validated `tools.json` allowlist and use built-in calculator/dictionary handlers.
- GitHub Actions builds debug APK artifacts on push, pull request and manual dispatch; tag `v*` additionally produces an unsigned release APK artifact.

## Build locally

Requirements: Android Studio with JDK 17, Android SDK Platform 35, Android NDK `27.2.12479018`, CMake `3.22.1`, and Gradle `8.10.2`.

Open the project root in Android Studio and sync Gradle. For command-line builds with Gradle 8.10.2 installed:

```bash
gradle :app:assembleDebug
```

The first native build downloads the pinned llama.cpp source through CMake FetchContent. An internet connection is required for the first build. Output: `app/build/outputs/apk/debug/app-debug.apk`.

## GitHub Actions

Push the project to a GitHub repository. The workflow at `.github/workflows/android.yml` builds a debug APK and publishes it as an Actions artifact. You can also start it from Actions → Android APK → Run workflow. Pushing a tag like `v0.3.0` additionally creates an unsigned release APK. Release signing is not configured; do not distribute the unsigned APK as a signed production release. The first native build downloads the pinned llama.cpp source, so the Actions runner needs network access to GitHub.

## Model formats

| Extension | Import behavior | Current inference |
|---|---|---|
| `.gguf` | Validate GGUF magic, copy to private storage | Supported by llama.cpp |
| `.pt` TorchScript | Inspect ZIP entry names only; never deserialize | Import only; export/adapter required |
| `.pt` / `.pth` state dict or checkpoint | Store as opaque data; never call `torch.load` | Import only; requires its model architecture and conversion |
| `.pte` | Import ExecuTorch model package | Requires a model-specific adapter/tokenizer/input schema |
| `.arena` | Safely unpack a flat ZIP bundle with one model and optional tool manifest | Same runtime limits as the contained model |

A `.pt` suffix does not define a universal executable model format. It may be a TorchScript archive, a `state_dict`, or a pickle-backed object. PyTorch itself warns not to load untrusted files with `torch.load`. AI Arena therefore never deserializes imported `.pt` files and never executes Python code embedded in a model archive.

For mobile PyTorch inference, the intended route is to reconstruct the model in a trusted conversion environment and export a compatible `.pte` artifact with ExecuTorch. The ExecuTorch runtime uses `.pte`; a generic `.pt` or state dict cannot simply be renamed to `.pte`. A `.pte` model also needs the correct tokenizer and model-specific input/output adapter before it can participate in text-generation benchmarks.

For a Hugging Face Transformers causal language model, use the model's full original directory (configuration, tokenizer and weights) for a GGUF conversion workflow rather than assuming a standalone `.pt` weight file is sufficient. The llama.cpp converter and model architecture support determine whether conversion is possible.

## Tool support (calculator / dictionary)

Models can be distributed as `.arena` bundles containing one model and a `tools.json` file. This is the safe alternative to embedding executable Python inside a model: the manifest declares an allowlisted operation and its data, while the actual handlers are implemented in Kotlin/C++. Currently supported tool IDs:

- `calculator.evaluate` — a bounded arithmetic parser supporting `+`, `-`, `*`, `/`, parentheses and decimal numbers. No `eval`.
- `dictionary.lookup` — dictionary lookup using manifest entries plus a tiny built-in sample dictionary.

Example: [`examples/tools.json`](examples/tools.json). Bundle layout: [`examples/arena-bundle/README.md`](examples/arena-bundle/README.md).

Arbitrary Python is intentionally not run inside the app. A `.py` file packaged with a model is rejected as an unknown bundle entry. A downloaded model must not be able to run arbitrary code on the phone. For PyTorch `.pt` files, the importer only classifies the archive; it never deserializes pickle or executes embedded code. This matters because PyTorch warns that loading untrusted pickle-backed checkpoints can execute code.

## Benchmark methodology and limitations

- Models are loaded one at a time, in A-then-B order.
- Prompts, maximum output-token limits, decoding mode and selected test cases are identical for both models. If a GGUF chat template is available and supported by llama.cpp, the prompt is wrapped in the model's `user` chat format; models without a template receive the raw prompt.
- The second model may inherit warmer CPU caches but also more device heat and thermal throttling; repeat comparisons and reverse model order for serious measurements.
- PSS is sampled after model load and each task; it is an approximate observed process memory value, not a hardware VRAM/RAM peak profiler.
- The task suite is a small starter suite, not a standardized leaderboard. Numeric exact checks and simple multilingual checks are deliberately transparent; coding checks are heuristic.
- Device temperature, battery mode, RAM pressure, Android version, ABI, model quantization, context size and thread count affect performance. Store these with exported reports before treating measurements as comparable.
- The app currently benchmarks only GGUF models. `.pt`/`.pth`/`.pte` are imported, identified and persisted, but are not yet executable through the current llama.cpp runner. ExecuTorch provides an Android AAR and loads `.pte` modules, but text generation still needs a compatible exported model, tokenizer and model-specific adapter; a generic `.pt` cannot be used as a drop-in substitute.

## Upstream references

- llama.cpp Android build guide: https://github.com/ggml-org/llama.cpp/blob/b13808/docs/android.md
- ExecuTorch Android runtime: https://docs.pytorch.org/executorch/stable/using-executorch-android.html
- ExecuTorch model export: https://docs.pytorch.org/executorch/stable/getting-started-setup.html
- PyTorch serialization safety: https://docs.pytorch.org/docs/stable/generated/torch.load.html
