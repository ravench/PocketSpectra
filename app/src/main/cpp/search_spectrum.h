// SPDX-License-Identifier: GPL-2.0-or-later
// Spectrum for the signal searches: 4096-point FFT over every sample of a dwell the caller starts.
#pragma once
#include <atomic>
#include <mutex>
#include "common.h"

struct kiss_fft_state;

// Beside the display spectrum (spectrum.h), which transforms 3 frames of 1024 samples per 40 ms,
// this one transforms every sample, in frames of N with a Hann window, for as long as a caller asked
// (begin()), and keeps two values per bin: the mean power over the dwell and the highest power of a
// single frame (a burst that is on for part of the dwell). Same dB scale as Spectrum: a full-scale
// tone reads about 0 dB in either. Nothing is computed while no dwell is asked for.
// Threads: feed() on the processing thread; begin(), read(), flush(), setSampleRate() on others.
class SearchSpectrum {
public:
    static constexpr int N = 4096;
    SearchSpectrum();
    ~SearchSpectrum();
    // the stick's sample rate (only sets how many frames a dwell of so many ms takes); drops a dwell
    void setSampleRate(uint32_t fs);
    // After a retune (as Spectrum::flush): skips the next samples, and a dwell asked for before is
    // dropped, so a result never mixes two frequencies.
    void flush(int skipSamples);
    // Asks for one dwell of dwellMs, starting with the first sample after any skip; returns its id.
    // A dwell still running is replaced.
    uint32_t begin(int dwellMs);
    // 1: the dwell id is complete, mean and max (N bins each, dB, DC in the middle) copied;
    // 0: still running; -1: dropped (retune, rate change, a newer begin()) or unknown id.
    int read(uint32_t id, float* mean, float* max);
    // processing thread: raw cu8 from the stick
    void feed(const uint8_t* cu8, size_t nBytes);

private:
    enum class State { Idle, Pending, Running, Ready, Dropped };
    void transform();
    void publish();
    kiss_fft_state* cfg_ = nullptr;
    std::vector<float> window_;
    std::vector<cf> frame_, out_;
    std::vector<float> sum_, max_;              // processing thread only
    std::vector<float> meanFront_, maxFront_;   // the result, under mtx_
    int fill_ = 0, skip_ = 0, frames_ = 0, need_ = 0;  // processing thread only
    uint32_t runId_ = 0;                         // processing thread: the dwell being summed
    // under mtx_
    std::mutex mtx_;
    State state_ = State::Idle;
    uint32_t id_ = 0;
    int reqFrames_ = 0, flushReq_ = -1;
    uint32_t fs_ = 1920000;
    // a dwell asked for or running, or a skip to apply: feed() looks at the rest only then
    std::atomic<bool> active_{false};
};
