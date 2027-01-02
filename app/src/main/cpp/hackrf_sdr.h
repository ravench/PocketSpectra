// SPDX-License-Identifier: GPL-2.0-or-later
// A HackRF One or a rad1o (the CCCamp 2015 badge, which runs HackRF firmware) on the phone's USB
// port, through libhackrf. Beside UsbSdr (RTL sticks), with the same SdrDevice interface: the
// engine asks for the rate of its function and gets unsigned 8-bit I/Q at that rate, as from an
// RTL stick. The HackRF itself runs at a multiple of it (at least 2 MS/s) and Decimator
// (hackrf_util.h) filters down, so every function works unchanged.
//
// RECEIVE ONLY. This class never calls a transmit function of libhackrf (hackrf_start_tx,
// hackrf_set_txvga_gain, the TX flush and the like) and offers no way to: Pocket Spectra only
// listens. The host test (tests/run_all.sh engine) checks that no such call is in this file or
// hackrf_sdr.cpp.
//
// What the HackRF has and the interface asks for:
//   gains           the combined table of hackrf_util.h over LNA, VGA and amplifier
//   tuner's AGC     the HackRF has none: a fixed middle setting (hackrf::autoGain)
//   ppm             no setter in libhackrf: applied to the tuned frequency and the sample rate
//   bias tee        the antenna port power (hackrf_set_antenna_enable), off unless switched on
//   direct sampling, tuner filter: not there (-1); the HackRF tunes from 1 MHz without them
//   setFrequency    up to 6 GHz
#pragma once
#include "hackrf.h"
#include "hackrf_util.h"
#include "sdr_device.h"
#include <atomic>
#include <condition_variable>
#include <mutex>
#include <vector>

class HackRfSdr : public SdrDevice {
public:
    // Opens the device behind the descriptor that Android's UsbManager granted. Owns fd from
    // here on (closed after the device), also when it fails: nullptr, *err < 0.
    static HackRfSdr* open(int fd, int* err);
    ~HackRfSdr() override;
    int tunerType() override { return 0; }  // not an RTL tuner
    bool rtlTuner() const override { return false; }
    bool wide() const override { return true; }
    std::string describe() override { return name_; }
    std::vector<int> gains() override { return hackrf::gains(); }
    int setGainMode(bool manual) override;
    int setGain(int tenthDb) override;
    int setAgc(bool) override { return 0; }  // nothing to switch off
    int setPpm(int ppm) override;
    int setBiasTee(bool on) override;
    int setDirectSampling(int mode) override { return mode == 0 ? 0 : -1; }
    int setFrequency(uint64_t hz) override;
    // Any rate the engine asks for whose multiple hackrf::factor() allows; the HackRF runs at
    // hackrf::hwRate(rate), libhackrf sets the baseband filter with it.
    int setSampleRate(uint32_t rate) override;
    // Engine::startStream() calls it before each new reader: a cancel() left over from stopping the
    // stream before (the engine repeats it until the reader has gone) must not end the new one at once.
    int resetBuffer() override;
    // Starts receiving and blocks until cancel(), or until the device stops (pulled out: kNoDevice).
    // The samples come in libhackrf's transfers (256 kB at the HackRF's rate); bufLen does not apply.
    int readAsync(SampleCallback cb, void* ctx, uint32_t bufLen) override;
    void cancel() override;
    void markLost() override { lost_.store(true); }
    // The transfer being filled when a command lands, and the HackRF's own buffer: from before it
    // (in bytes at the engine's rate)
    size_t inFlightBytes() override;
    void setLevelTap(std::atomic<uint64_t>* clipped, std::atomic<uint64_t>* seen) override;

private:
    HackRfSdr(hackrf_device* d, int fd, std::string name) : d_(d), fd_(fd), name_(std::move(name)) {}
    static int onTransfer(hackrf_transfer* t);
    int applyGain();
    int applyRate(uint32_t rate);

    hackrf_device* d_;
    int fd_;
    std::string name_;
    bool manual_ = false;
    int gain_ = 0;              // tenths of a dB, when manual_
    int ppm_ = 0;
    uint64_t hz_ = 0;           // asked for, before the correction
    uint32_t rate_ = 0;         // the engine's rate set last
    std::atomic<int> k_{1};     // and its factor
    std::atomic<bool> lost_{false};
    // readAsync() and the transfers of libhackrf's own thread
    std::mutex mtx_;
    std::condition_variable cv_;
    bool stop_ = false;
    SampleCallback cb_ = nullptr;
    void* ctx_ = nullptr;
    // libhackrf's thread, and setSampleRate() between streams (decMtx_)
    std::mutex decMtx_;
    hackrf::Decimator dec_;
    std::vector<uint8_t> out_;
};
