// SPDX-License-Identifier: GPL-2.0-or-later
// Spectrum for the signal searches, see search_spectrum.h.
#include "search_spectrum.h"
#include "dsp.h"
#include "libs/kiss_fft/kiss_fft.h"  // welle.io's KISS FFT, as in spectrum.cpp

SearchSpectrum::SearchSpectrum() {
    cfg_ = kiss_fft_alloc(N, 0, nullptr, nullptr);
    // Hann window normalised to a sum of 1, as in spectrum.cpp: the same dB scale at any size
    window_.resize(N);
    float sum = 0;
    for (int i = 0; i < N; i++) {
        window_[i] = 0.5f - 0.5f * std::cos(2 * dsp::kPi * i / (N - 1));
        sum += window_[i];
    }
    for (auto& w : window_) w /= sum;
    frame_.resize(N);
    out_.resize(N);
    sum_.assign(N, 0.f);
    max_.assign(N, 0.f);
    meanFront_.assign(N, -120.f);
    maxFront_.assign(N, -120.f);
}

SearchSpectrum::~SearchSpectrum() { kiss_fft_free(cfg_); }

void SearchSpectrum::setSampleRate(uint32_t fs) {
    std::lock_guard<std::mutex> l(mtx_);
    fs_ = fs;
    if (state_ == State::Pending || state_ == State::Running) state_ = State::Dropped;
}

void SearchSpectrum::flush(int skipSamples) {
    std::lock_guard<std::mutex> l(mtx_);
    flushReq_ = std::max(0, skipSamples);
    if (state_ == State::Pending || state_ == State::Running) state_ = State::Dropped;
    active_.store(true, std::memory_order_release);
}

uint32_t SearchSpectrum::begin(int dwellMs) {
    std::lock_guard<std::mutex> l(mtx_);
    const double samples = (double)std::max(1, dwellMs) * fs_ / 1000.0;
    reqFrames_ = std::max(1, (int)std::ceil(samples / N));
    if (++id_ == 0) id_ = 1;  // 0 is never an id
    state_ = State::Pending;
    active_.store(true, std::memory_order_release);
    return id_;
}

int SearchSpectrum::read(uint32_t id, float* mean, float* max) {
    std::lock_guard<std::mutex> l(mtx_);
    if (id != id_) return -1;
    switch (state_) {
        case State::Ready:
            std::memcpy(mean, meanFront_.data(), N * sizeof(float));
            std::memcpy(max, maxFront_.data(), N * sizeof(float));
            return 1;
        case State::Pending:
        case State::Running: return 0;
        default: return -1;
    }
}

void SearchSpectrum::feed(const uint8_t* cu8, size_t nBytes) {
    const size_t n = nBytes / 2;
    size_t i = 0;
    bool running = false;
    if (active_.load(std::memory_order_acquire)) {
        std::lock_guard<std::mutex> l(mtx_);
        if (flushReq_ >= 0) {
            skip_ = flushReq_;
            flushReq_ = -1;
            fill_ = 0;
        }
        if (state_ == State::Pending) {  // a new dwell: from the next sample after the skip
            runId_ = id_;
            need_ = reqFrames_;
            frames_ = 0;
            fill_ = 0;
            std::fill(sum_.begin(), sum_.end(), 0.f);
            std::fill(max_.begin(), max_.end(), 0.f);
            state_ = State::Running;
        }
        running = state_ == State::Running;
        if (!running) active_.store(false, std::memory_order_relaxed);
    }
    while (i < n) {
        if (skip_ > 0) {
            size_t s = std::min<size_t>(skip_, n - i);
            skip_ -= (int)s;
            i += s;
            continue;
        }
        if (!running) return;  // nothing asked for: no work beyond counting down a skip
        size_t take = std::min<size_t>(N - fill_, n - i);
        cu8ToComplex(cu8 + 2 * i, &frame_[fill_], take);
        fill_ += (int)take;
        i += take;
        if (fill_ == N) {
            fill_ = 0;
            transform();
            if (++frames_ >= need_) {
                publish();
                return;  // the rest of this chunk is not needed
            }
        }
    }
}

// One windowed frame: power per bin into the sum and the maximum.
void SearchSpectrum::transform() {
    for (int k = 0; k < N; k++) frame_[k] *= window_[k];
    kiss_fft(cfg_, reinterpret_cast<kiss_fft_cpx*>(frame_.data()), reinterpret_cast<kiss_fft_cpx*>(out_.data()));
    for (int k = 0; k < N; k++) {
        const float p = std::norm(out_[k]);
        sum_[k] += p;
        if (p > max_[k]) max_[k] = p;
    }
}

// The dwell is complete: dB values (fftshifted) for read(), unless it was dropped meanwhile.
void SearchSpectrum::publish() {
    std::vector<float> mean(N), max(N);
    const float scale = 1.0f / frames_;
    for (int k = 0; k < N; k++) {
        const int src = (k + N / 2) % N;
        mean[k] = 10.f * std::log10(sum_[src] * scale + 1e-12f);
        max[k] = 10.f * std::log10(max_[src] + 1e-12f);
    }
    std::lock_guard<std::mutex> l(mtx_);
    if (state_ != State::Running || id_ != runId_) return;  // dropped or replaced: a newer begin() is pending
    meanFront_.swap(mean);
    maxFront_.swap(max);
    state_ = State::Ready;
    active_.store(false, std::memory_order_relaxed);
}
