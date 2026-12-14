#include "dsp.hpp"
#include <omp.h> // SONA PATCH
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <iostream>
#include <memory>
#include <string>
#include <unsupported/Eigen/FFT>
#include <vector>

// forward declaration of inner stft
void stft_inner(struct demucscpp::stft_buffers &stft_buf,
                Eigen::FFT<float> &cfg);

void istft_inner(struct demucscpp::stft_buffers &stft_buf,
                 Eigen::FFT<float> &cfg);

// reflect padding
void pad_signal(struct demucscpp::stft_buffers &stft_buf)
{
    // copy from stft_buf.padded_waveform_mono_in+pad into stft_buf.pad_start,
    // stft_buf.pad_end
    std::copy_n(stft_buf.padded_waveform_mono_in.begin() + stft_buf.pad,
                stft_buf.pad, stft_buf.pad_start.begin());
    std::copy_n(stft_buf.padded_waveform_mono_in.end() - 2 * stft_buf.pad,
                stft_buf.pad, stft_buf.pad_end.begin());

    std::reverse(stft_buf.pad_start.begin(), stft_buf.pad_start.end());
    std::reverse(stft_buf.pad_end.begin(), stft_buf.pad_end.end());

    // copy stft_buf.pad_start into stft_buf.padded_waveform_mono_in
    std::copy_n(stft_buf.pad_start.begin(), stft_buf.pad,
                stft_buf.padded_waveform_mono_in.begin());

    // copy stft_buf.pad_end into stft_buf.padded_waveform_mono_in
    std::copy_n(stft_buf.pad_end.begin(), stft_buf.pad,
                stft_buf.padded_waveform_mono_in.end() - stft_buf.pad);
}

Eigen::FFT<float> get_fft_cfg()
{
    Eigen::FFT<float> cfg;

    cfg.SetFlag(Eigen::FFT<float>::Speedy);
    // cfg.SetFlag(Eigen::FFT<float>::HalfSpectrum);
    // cfg.SetFlag(Eigen::FFT<float>::Unscaled);

    return cfg;
}

void demucscpp::stft(struct stft_buffers &stft_buf)
{
    // get the fft config
    Eigen::FFT<float> cfg = get_fft_cfg();

    /*****************************************/
    /*  operate on each channel sequentially */
    /*****************************************/

    for (int channel = 0; channel < 2; ++channel)
    {
        Eigen::VectorXf row_vec = stft_buf.waveform.row(channel);

        std::copy_n(row_vec.data(), row_vec.size(),
                    stft_buf.padded_waveform_mono_in.begin() + stft_buf.pad);

        // apply padding equivalent to center padding with center=True
        // in torch.stft:
        // https://pytorch.org/docs/stable/generated/torch.stft.html

        // reflect pads stft_buf.padded_waveform_mono in-place
        pad_signal(stft_buf);

        // does forward fft on stft_buf.padded_waveform_mono, stores spectrum in
        // complex_spec_mono
        stft_inner(stft_buf, cfg);

        // SONA PATCH: parallel, frame-major copy
#pragma omp parallel for schedule(static)
        for (int j = 0; j < stft_buf.nb_frames; ++j)
        {
            for (int i = 0; i < stft_buf.nb_bins; ++i)
            {
                stft_buf.spec(channel, i, j) = stft_buf.complex_spec_mono[j][i];
            }
        }
    }
}

void demucscpp::istft(struct stft_buffers &stft_buf)
{
    // get the fft config
    Eigen::FFT<float> cfg = get_fft_cfg();

    /*****************************************/
    /*  operate on each channel sequentially */
    /*****************************************/

    for (int channel = 0; channel < 2; ++channel)
    {
        // Populate the nested vectors
        // SONA PATCH: parallel, frame-major copy
#pragma omp parallel for schedule(static)
        for (int j = 0; j < stft_buf.nb_frames; ++j)
        {
            for (int i = 0; i < stft_buf.nb_bins; ++i)
            {
                stft_buf.complex_spec_mono[j][i] = stft_buf.spec(channel, i, j);
            }
        }

        // does inverse fft on stft_buf.complex_spec_mono, stores waveform in
        // padded_waveform_mono
        istft_inner(stft_buf, cfg);

        // copies waveform_mono into stft_buf.waveform past first pad samples
        stft_buf.waveform.row(channel) = Eigen::Map<Eigen::MatrixXf>(
            stft_buf.padded_waveform_mono_out.data() + stft_buf.pad, 1,
            stft_buf.padded_waveform_mono_out.size() - FFT_WINDOW_SIZE);
    }
}

// SONA PATCH: stft_inner / istft_inner run the per-frame FFTs in parallel, with one FFT object and one frame
// buffer per thread (prepared before the parallel region, so nothing allocates inside it). istft does the
// overlap-add afterwards, per output sample and in increasing frame order, so its sums are bit-identical to
// upstream's sequential accumulation.
namespace
{
struct FftWorkers
{
    std::vector<Eigen::FFT<float>> cfg;
    std::vector<std::vector<float>> real;
    std::vector<std::vector<std::complex<float>>> cplx;

    explicit FftWorkers(int n)
        : cfg(n), real(n, std::vector<float>(demucscpp::FFT_WINDOW_SIZE)),
          cplx(n, std::vector<std::complex<float>>(demucscpp::FFT_WINDOW_SIZE))
    {
        for (int t = 0; t < n; ++t)
        {
            cfg[t].SetFlag(Eigen::FFT<float>::Speedy);
            // create the forward and inverse plans and scratch buffers now
            cfg[t].fwd(cplx[t], real[t]);
            cfg[t].inv(real[t], cplx[t]);
        }
    }
};

// Eigen's FFT::fwd(vector) resizes its output to the FFT size: do it before the parallel region.
void reserve_spectra(struct demucscpp::stft_buffers &stft_buf)
{
    for (auto &v : stft_buf.complex_spec_mono)
        if (v.size() < static_cast<size_t>(demucscpp::FFT_WINDOW_SIZE))
            v.resize(demucscpp::FFT_WINDOW_SIZE);
}
} // namespace

void stft_inner(struct demucscpp::stft_buffers &stft_buf,
                Eigen::FFT<float> &)
{
    const int n_frames = static_cast<int>(
        (stft_buf.padded_waveform_mono_in.size() - demucscpp::FFT_WINDOW_SIZE) /
            demucscpp::FFT_HOP_SIZE +
        1);
    const int nt = omp_get_max_threads();
    FftWorkers w(nt);
    reserve_spectra(stft_buf);

#pragma omp parallel for schedule(static) num_threads(nt)
    for (int frame_idx = 0; frame_idx < n_frames; ++frame_idx)
    {
        const int t = omp_get_thread_num();
        const std::size_t start =
            static_cast<std::size_t>(frame_idx) * demucscpp::FFT_HOP_SIZE;
        std::vector<float> &windowed = w.real[t];
        // Apply window and run FFT
        for (int i = 0; i < demucscpp::FFT_WINDOW_SIZE; ++i)
        {
            windowed[i] =
                stft_buf.padded_waveform_mono_in[start + i] * stft_buf.window[i];
        }
        w.cfg[t].fwd(stft_buf.complex_spec_mono[frame_idx], windowed);
        // now scale stft_buf.complex_spec_mono[frame_idx] by 1.0f /
        // sqrt(float(FFT_WINDOW_SIZE)))
        for (int i = 0; i < demucscpp::FFT_WINDOW_SIZE / 2 + 1; ++i)
        {
            stft_buf.complex_spec_mono[frame_idx][i] *=
                1.0f / sqrt(float(demucscpp::FFT_WINDOW_SIZE));
        }
    }
}

void istft_inner(struct demucscpp::stft_buffers &stft_buf,
                 Eigen::FFT<float> &)
{
    const int N = demucscpp::FFT_WINDOW_SIZE;
    const int hop = demucscpp::FFT_HOP_SIZE;
    const int n_frames = stft_buf.nb_frames;
    const int nt = omp_get_max_threads();
    FftWorkers w(nt);
    std::vector<float> frames(static_cast<std::size_t>(n_frames) * N);

#pragma omp parallel for schedule(static) num_threads(nt)
    for (int frame_idx = 0; frame_idx < n_frames; ++frame_idx)
    {
        const int t = omp_get_thread_num();
        // undo sqrt(nfft) scaling
        for (int i = 0; i < N / 2 + 1; ++i)
        {
            stft_buf.complex_spec_mono[frame_idx][i] *= sqrt(float(N));
        }
        // Run iFFT
        w.cfg[t].inv(w.real[t], stft_buf.complex_spec_mono[frame_idx]);
        std::copy_n(w.real[t].data(), N,
                    frames.data() + static_cast<std::size_t>(frame_idx) * N);
    }

    // Apply window and overlap-add: x[start+i] is normalized by the sum of squared window values
    // https://github.com/librosa/librosa/blob/main/librosa/core/spectrum.py#L613
    // 1e-8f is a small number to avoid division by zero
    std::vector<float> &out = stft_buf.padded_waveform_mono_out;
    const std::ptrdiff_t n_out = static_cast<std::ptrdiff_t>(out.size());
#pragma omp parallel for schedule(static)
    for (std::ptrdiff_t n = 0; n < n_out; ++n)
    {
        float acc = 0.0f;
        int f_first = n >= N ? static_cast<int>((n - N) / hop + 1) : 0;
        int f_last = std::min<std::ptrdiff_t>(n / hop, n_frames - 1);
        for (int f = f_first; f <= f_last; ++f)
        {
            const int i = static_cast<int>(n - static_cast<std::ptrdiff_t>(f) * hop);
            acc += frames[static_cast<std::size_t>(f) * N + i] *
                   stft_buf.window[i] * 1.0f / float(N) /
                   (stft_buf.normalized_window[n] + 1e-8f);
        }
        out[n] = acc;
    }
}
