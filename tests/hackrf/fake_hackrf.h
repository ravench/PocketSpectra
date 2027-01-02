// SPDX-License-Identifier: GPL-2.0-or-later
// Fake libhackrf (fake_hackrf.cpp): what HackRfSdr set, and the signal it delivers.
#pragma once
#include "hackrf.h"
#include <atomic>
#include <mutex>
#include <vector>

namespace fakehrf {
// a complex tone [hz] from the tuned centre, amplitude in ADC steps; with [burst] > 0 on only for
// the first [burst] s of every [period] s
struct Tone { double hz, amp, phase = 0, burst = 0, period = 1; };
extern std::atomic<int> opened, closed;
extern std::atomic<uint64_t> freq;    // last frequency set
extern std::atomic<double> rate;      // last sample rate set
extern std::atomic<int> lna, vga, amp, antenna, rateCalls;
extern std::atomic<uint32_t> filterHz;  // set apart from the rate (0: never)
extern std::atomic<bool> realtime;    // deliver at the sample rate instead of as fast as possible
extern std::atomic<bool> failOpen;
extern std::atomic<uint64_t> delivered;  // bytes handed to the callback
extern std::atomic<int> stopAfter;    // transfers until the device is gone (-1: never)
extern uint8_t board;                 // what hackrf_board_id_read reports
// tones, noise (standard deviation per component, ADC steps), DC offset of I and Q
void set(std::vector<Tone> tones, double noise, double dcI = 0, double dcQ = 0);
}  // namespace fakehrf
