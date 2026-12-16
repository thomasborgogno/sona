# Vendored third-party sources

Only the files needed to build `libsona_demucs.so` are vendored (no nested git repos, no build files,
tests or CLI apps). stdout/stderr logging is redirected to logcat by `sona_demucs_jni.cpp`.
Eigen is unmodified.

## Sona patches to demucs.cpp

Upstream demucs.cpp is mostly single-threaded (only Eigen's GEMM uses OpenMP, and on big.LITTLE its threads
busy-wait so 4 threads were slower than 1) and spends most of its time in strided tensor shuffles, im2col copies
and scalar element-wise loops. The patches below make the hot paths multithreaded and copy-free. The model math
is unchanged: output matches upstream within float rounding (SNR ~70 dB, max abs error ~1e-4). They are marked
`// SONA PATCH` in the code.

| File | Change |
|---|---|
| `src/sona_parallel.hpp` (new) | OpenMP helpers: tiled parallel transpose/`shuffle3`, 2D-tiled parallel GEMM (`sona::gemm`, single-threaded Eigen GEMM per tile), vectorized GELU, parallel add, row mean/variance with double accumulators. Parallel regions never allocate, throw or call back. |
| `src/conv.hpp` | Rewritten conv2d/conv1d/transposed conv: im2col straight into GEMM layout (blocked per thread or full + tiled GEMM), GEMM output written in place, fused bias/GELU, no tensor shuffles. Same public signatures. |
| `src/layers.hpp` | `layer_scale` as a parallel contiguous loop. |
| `src/layers.cpp` | `group_norm` (1 group, plus fused GELU), `layer_norm`, `glu`: parallel/vectorized; dconv residual adds via `sona::add`; `common_encoder_layer`: no copies, parallel GEMMs, attention computed per (head, query block) with a vectorized softmax instead of full score/replicated max/sum matrices. |
| `src/encdec.cpp`, `src/crosstransformer.cpp` | v4 `.shuffle()` calls replaced by `sona::shuffle3`. |
| `src/model_inference.cpp` | v4: parallel CaC copy and frequency embedding, `sona::shuffle3`; output mask/iSTFT/time-branch sum without intermediate 4D copies. Progress callbacks stay outside parallel regions. |
| `src/dsp.cpp` | STFT/iSTFT: per-thread FFT plans, frames transformed in parallel; overlap-add keeps the upstream summation order. |

Thread setup (count, pinning to the big cores) lives outside the vendored code in `../sona_threads.hpp`.

| Directory | Project | URL | Commit | License |
|---|---|---|---|---|
| `demucs.cpp/` | demucs.cpp (Sevag H.) — `src/` and `LICENSE` only | https://github.com/sevagh/demucs.cpp | `4edae497a114de1ccb17ac9b4a2b8fc0144714d7` | MIT (`demucs.cpp/LICENSE`) |
| `eigen/` | Eigen — `Eigen/`, `unsupported/Eigen/` and `COPYING.*` only (submodule `vendor/eigen` of demucs.cpp) | https://gitlab.com/libeigen/eigen | `dd8c71e62852b2fe429edb6682ac91fd1c578a26` | MPL2 (some files BSD/Apache/MINPACK, see `eigen/COPYING.*`) |

Model weights are not vendored: `DemucsModelManager` downloads
`ggml-model-htdemucs-6s-f16.bin` (54 855 129 bytes) from
https://huggingface.co/datasets/Retrobear/demucs.cpp (converted from Meta's `htdemucs_6s`, MIT).

## opus

[libopus](https://github.com/xiph/opus) v1.5.2 (tag `v1.5.2`, commit ddbe483), BSD 3-clause (see `opus/COPYING`).
Unmodified; `.git`, `.github`, `tests`, `doc`, `training` and `dnn/torch` removed. Built static (float, no DNN
features) into `libsona_demucs.so` and used only to decode our own Ogg Opus stems for the playback cache
(`sona_opus_jni.cpp`), because the platform decoder is far too slow on some devices.
