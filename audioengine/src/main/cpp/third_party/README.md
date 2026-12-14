# Vendored third-party code

Header-only libraries, copied without their `.git` directories, tests, web builds or command-line tools.
Do not edit in place; to upgrade, replace the folder with a newer tag and update this file.

| Folder | Source | Version | License |
|---|---|---|---|
| `signalsmith-stretch/` | https://github.com/Signalsmith-Audio/signalsmith-stretch | tag `1.4.0` (commit `a670068d9aeb64913331d5cc29337b19a457a7df`) | MIT, see `signalsmith-stretch/LICENSE.txt` |
| `signalsmith-linear/` | https://github.com/Signalsmith-Audio/linear | tag `0.6.4` (commit `de55e6a50ffcf6f8f43f649692d94691c7025151`) | MIT, see `signalsmith-linear/LICENSE.txt` |

Signalsmith Stretch 1.4.0 depends on Signalsmith Linear (FFT/STFT): its `CMakeLists.txt` would fetch `linear` tag 0.6.4
with FetchContent, so that exact tag is vendored here instead. Linear is used with its built-in FFT (no Accelerate,
IPP, PFFFT or xsimd).

Included files:
- `signalsmith-stretch/`: `signalsmith-stretch.h`, `include/`, `LICENSE.txt`, `README.md`
- `signalsmith-linear/`: top-level headers, `include/`, `platform/`, `LICENSE.txt`, `README.md`
