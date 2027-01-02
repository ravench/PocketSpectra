// SPDX-License-Identifier: GPL-2.0-or-later
// Fake libhackrf for the host tests: records what HackRfSdr sets and delivers synthetic signed
// 8-bit I/Q (tones at chosen offsets from the tuned centre, noise, a DC offset as the HackRF's LO
// leakage) from its own thread in transfers of libhackrf's size. No device, no USB.
#include "fake_hackrf.h"
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <random>
#include <thread>

struct hackrf_device {
    std::atomic<bool> streaming{false};
    std::thread th;
};

namespace fakehrf {
std::atomic<int> opened{0}, closed{0};
std::atomic<uint64_t> freq{0};
std::atomic<double> rate{0};
std::atomic<int> lna{-1}, vga{-1}, amp{-1}, antenna{-1};
std::atomic<uint32_t> filterHz{0};
std::atomic<int> rateCalls{0};
std::atomic<bool> realtime{false};
std::atomic<bool> failOpen{false};
std::atomic<uint64_t> delivered{0};
std::atomic<int> stopAfter{-1};  // transfers until the device "is pulled out" (-1: never)
std::mutex mtx;
std::vector<Tone> tones;
double noise = 0, dcI = 0, dcQ = 0;
uint8_t board = BOARD_ID_HACKRF1_OG;
void set(std::vector<Tone> t, double n, double di, double dq) {
    std::lock_guard<std::mutex> l(mtx);
    tones = std::move(t); noise = n; dcI = di; dcQ = dq;
}
}  // namespace fakehrf

using namespace fakehrf;

extern "C" {
int hackrf_open_by_fd(int, hackrf_device** d) {
    if (failOpen) return HACKRF_ERROR_LIBUSB;
    *d = new hackrf_device;
    opened++;
    return HACKRF_SUCCESS;
}
int hackrf_close(hackrf_device* d) {
    if (d->th.joinable()) { d->streaming = false; d->th.join(); }
    delete d;
    closed++;
    return HACKRF_SUCCESS;
}
const char* hackrf_error_name(enum hackrf_error) { return "fake error"; }
int hackrf_board_id_read(hackrf_device*, uint8_t* v) { *v = board; return HACKRF_SUCCESS; }
int hackrf_version_string_read(hackrf_device*, char* v, uint8_t len) { std::strncpy(v, "fake-1.0", len); return HACKRF_SUCCESS; }
const char* hackrf_board_id_name(enum hackrf_board_id id) {
    return id == BOARD_ID_RAD1O ? "rad1o" : id == BOARD_ID_HACKRF1_OG || id == BOARD_ID_HACKRF1_R9 ? "HackRF One" : "unknown";
}
int hackrf_set_amp_enable(hackrf_device*, const uint8_t v) { amp = v; return HACKRF_SUCCESS; }
int hackrf_set_antenna_enable(hackrf_device*, const uint8_t v) { antenna = v; return HACKRF_SUCCESS; }
int hackrf_set_lna_gain(hackrf_device*, uint32_t v) { lna = (int)v; return HACKRF_SUCCESS; }
int hackrf_set_vga_gain(hackrf_device*, uint32_t v) { vga = (int)v; return HACKRF_SUCCESS; }
int hackrf_set_freq(hackrf_device*, const uint64_t hz) { freq = hz; return HACKRF_SUCCESS; }
int hackrf_set_sample_rate(hackrf_device*, const double hz) {
    if (hz < 1e6 || hz > 20.5e6) return HACKRF_ERROR_INVALID_PARAM;
    rate = hz; rateCalls++;
    return HACKRF_SUCCESS;
}
int hackrf_set_baseband_filter_bandwidth(hackrf_device*, const uint32_t hz) { filterHz = hz; return HACKRF_SUCCESS; }
size_t hackrf_get_transfer_buffer_size(hackrf_device*) { return 262144; }
int hackrf_is_streaming(hackrf_device* d) { return d->streaming ? HACKRF_TRUE : HACKRF_ERROR_STREAMING_STOPPED; }
int hackrf_start_rx(hackrf_device* d, hackrf_sample_block_cb_fn cb, void* ctx) {
    if (d->th.joinable()) return HACKRF_ERROR_BUSY;
    d->streaming = true;
    d->th = std::thread([d, cb, ctx] {
        std::vector<uint8_t> buf(262144);
        std::mt19937 rng(7);
        std::normal_distribution<double> g(0, 1);
        double t = 0;  // seconds since the start
        auto t0 = std::chrono::steady_clock::now();
        int n = 0;
        while (d->streaming) {
            std::vector<Tone> tn;
            double ns, di, dq;
            { std::lock_guard<std::mutex> l(mtx); tn = tones; ns = noise; di = dcI; dq = dcQ; }
            const double fs = rate.load();
            for (size_t i = 0; i < buf.size(); i += 2) {
                double x = di + ns * g(rng), y = dq + ns * g(rng);
                for (auto& o : tn) {
                    const double p = 2 * M_PI * o.hz * t + o.phase;
                    const bool on = o.burst <= 0 || std::fmod(t, o.period) < o.burst;
                    if (on) { x += o.amp * std::cos(p); y += o.amp * std::sin(p); }
                }
                t += 1 / fs;
                const long a = std::lround(x), b = std::lround(y);
                buf[i] = (uint8_t)(int8_t)std::max(-128L, std::min(127L, a));
                buf[i + 1] = (uint8_t)(int8_t)std::max(-128L, std::min(127L, b));
            }
            hackrf_transfer tr{};
            tr.device = d; tr.buffer = buf.data(); tr.buffer_length = (int)buf.size(); tr.valid_length = (int)buf.size(); tr.rx_ctx = ctx;
            if (cb(&tr) != 0) { d->streaming = false; break; }
            delivered += buf.size();
            if (stopAfter >= 0 && ++n >= stopAfter) { d->streaming = false; break; }
            if (realtime) std::this_thread::sleep_until(t0 + std::chrono::duration<double>(t));
        }
    });
    return HACKRF_SUCCESS;
}
int hackrf_stop_rx(hackrf_device* d) {
    d->streaming = false;
    if (d->th.joinable()) d->th.join();
    return HACKRF_SUCCESS;
}
}
