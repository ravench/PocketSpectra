// SPDX-License-Identifier: GPL-2.0-or-later
// HackRF One / rad1o through libhackrf, receive only; see hackrf_sdr.h.
#include "hackrf_sdr.h"
#include "common.h"
#include <chrono>
#include <cstring>
#include <sys/resource.h>
#include <unistd.h>

HackRfSdr* HackRfSdr::open(int fd, int* err) {
    hackrf_device* d = nullptr;
    const int r = hackrf_open_by_fd(fd, &d);
    if (r != HACKRF_SUCCESS || !d) {
        LOGW("hackrf: cannot open (%s)", hackrf_error_name((hackrf_error)r));
        ::close(fd);
        *err = -1;
        return nullptr;
    }
    *err = 0;
    uint8_t id = BOARD_ID_UNDETECTED;
    char version[256] = {0};
    hackrf_board_id_read(d, &id);
    hackrf_version_string_read(d, version, sizeof version - 1);
    std::string name = hackrf_board_id_name((hackrf_board_id)id);
    if (id == BOARD_ID_UNRECOGNIZED || id == BOARD_ID_UNDETECTED || name == "unknown") name = "HackRF";
    auto* h = new HackRfSdr(d, fd, name);
    // the HackRF starts with whatever the last program left: amplifier and antenna power off,
    // the middle gain, the rate the engine starts with
    hackrf_set_amp_enable(d, 0);
    hackrf_set_antenna_enable(d, 0);
    h->applyGain();
    h->setSampleRate(1920000);
    LOGI("hackrf: %s, firmware %s", name.c_str(), version);
    return h;
}

HackRfSdr::~HackRfSdr() {
    hackrf_close(d_);  // libusb does not close a wrapped descriptor
    ::close(fd_);
}

int HackRfSdr::applyGain() {
    const hackrf::Gain g = manual_ ? hackrf::gainNear(gain_) : hackrf::autoGain();
    int r = hackrf_set_amp_enable(d_, g.amp ? 1 : 0);
    if (r == HACKRF_SUCCESS) r = hackrf_set_lna_gain(d_, (uint32_t)g.lna);
    if (r == HACKRF_SUCCESS) r = hackrf_set_vga_gain(d_, (uint32_t)g.vga);
    return r == HACKRF_SUCCESS ? 0 : -1;
}
int HackRfSdr::setGainMode(bool manual) { manual_ = manual; return applyGain(); }
int HackRfSdr::setGain(int tenthDb) { gain_ = tenthDb; return manual_ ? applyGain() : 0; }

int HackRfSdr::setPpm(int ppm) {
    if (ppm == ppm_) return 0;
    ppm_ = ppm;
    int r = hz_ ? setFrequency(hz_) : 0;
    if (rate_ && applyRate(rate_) != 0) r = -1;
    return r;
}

int HackRfSdr::setBiasTee(bool on) { return hackrf_set_antenna_enable(d_, on ? 1 : 0) == HACKRF_SUCCESS ? 0 : -1; }

int HackRfSdr::setFrequency(uint64_t hz) {
    hz_ = hz;
    return hackrf_set_freq(d_, hackrf::tuneHz(hz, ppm_)) == HACKRF_SUCCESS ? 0 : -1;
}

// libhackrf picks a fraction for the corrected rate and sets the baseband filter with it
// (hackrf::filter(): 75 % of the rate).
int HackRfSdr::applyRate(uint32_t rate) {
    if (hackrf_set_sample_rate(d_, hackrf::rateHz(hackrf::hwRate(rate), ppm_)) != HACKRF_SUCCESS) return -1;
    if (hackrf::factor(rate) == 1 && hackrf_set_baseband_filter_bandwidth(d_, hackrf::filter(rate, 0.95)) != HACKRF_SUCCESS) return -1;
    return 0;
}

int HackRfSdr::setSampleRate(uint32_t rate) {
    const int k = hackrf::factor(rate);
    if (k == 0) return -1;
    if (applyRate(rate) != 0) {
        // the clock may be half set: back to the rate it had; if even that fails, the device is gone
        if (rate_ && applyRate(rate_) != 0) {
            LOGW("hackrf: no sample rate can be set any more");
            lost_.store(true);
            return kNoDevice;
        }
        return -1;
    }
    rate_ = rate;
    std::lock_guard<std::mutex> l(decMtx_);
    if (k != dec_.factor() || dec_.taps() <= 1) dec_.setup(k);
    k_.store(k);
    return 0;
}

size_t HackRfSdr::inFlightBytes() {
    return ((size_t)hackrf_get_transfer_buffer_size(d_) + 32768) / (size_t)std::max(1, k_.load());
}

void HackRfSdr::setLevelTap(std::atomic<uint64_t>* clipped, std::atomic<uint64_t>* seen) {
    std::lock_guard<std::mutex> l(decMtx_);
    dec_.setTap(clipped, seen);
}

// libhackrf's thread: filtered and decimated to the engine's rate, handed on as one buffer
int HackRfSdr::onTransfer(hackrf_transfer* t) {
    auto* self = static_cast<HackRfSdr*>(t->rx_ctx);
    if (self->lost_.load()) return -1;
    // libhackrf's event thread starts at the default priority, below the processing (-10): as
    // the reader of an RTL stick, it gets -16, a late reader loses samples. Per thread on Linux.
    static thread_local bool raised = false;
    if (!raised) { setpriority(PRIO_PROCESS, 0, -16); raised = true; }
    const size_t n = (size_t)t->valid_length & ~(size_t)1;
    size_t m;
    {
        std::lock_guard<std::mutex> l(self->decMtx_);
        self->out_.resize(n / (size_t)std::max(1, self->dec_.factor()) + 2);
        m = self->dec_.process(reinterpret_cast<const int8_t*>(t->buffer), n, self->out_.data());
    }
    if (m) self->cb_(self->out_.data(), (uint32_t)m, self->ctx_);
    return 0;
}

int HackRfSdr::readAsync(SampleCallback cb, void* ctx, uint32_t) {
    {
        std::lock_guard<std::mutex> l(mtx_);
        if (stop_) { stop_ = false; return 0; }  // cancelled before it began
        cb_ = cb;
        ctx_ = ctx;
    }
    if (hackrf_start_rx(d_, &HackRfSdr::onTransfer, this) != HACKRF_SUCCESS) return kNoDevice;
    int r = 0;
    {
        std::unique_lock<std::mutex> l(mtx_);
        while (!stop_) {
            cv_.wait_for(l, std::chrono::milliseconds(200));
            // a transfer that failed ends the streaming: the device is gone
            if (!stop_ && hackrf_is_streaming(d_) != HACKRF_TRUE) { r = kNoDevice; break; }
        }
        stop_ = false;
    }
    hackrf_stop_rx(d_);
    return r;
}

int HackRfSdr::resetBuffer() {
    std::lock_guard<std::mutex> l(mtx_);
    stop_ = false;
    return 0;
}

void HackRfSdr::cancel() {
    std::lock_guard<std::mutex> l(mtx_);
    stop_ = true;
    cv_.notify_all();
}
