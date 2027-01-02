// SPDX-License-Identifier: GPL-2.0-or-later
// Sample source for the Engine: either a stick on the phone's USB port (librtlsdr) or a stick on
// another computer that serves it with rtl_tcp over LAN/WLAN. Both deliver unsigned 8-bit I/Q
// pairs through the same callback, so everything behind the Engine works unchanged. A HackRF One
// or rad1o on the USB port (hackrf_sdr.h) delivers the same.
#pragma once
#include <atomic>
#include <climits>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

struct rtlsdr_dev;

// librtlsdr's async callback signature (also used for the network source)
using SampleCallback = void (*)(unsigned char* buf, uint32_t len, void* ctx);

// Return codes follow librtlsdr: >= 0 ok, < 0 error; kNoDevice means "gone for good".
class SdrDevice {
public:
    static constexpr int kNoDevice = -4;  // = LIBUSB_ERROR_NO_DEVICE, Engine marks the stick lost
    virtual ~SdrDevice() = default;

    virtual int tunerType() = 0;  // librtlsdr enum: 1 E4000 ... 5 R820T, 6 R828D
    virtual std::string describe() = 0;
    virtual std::vector<int> gains() = 0;  // tenths of a dB
    virtual int setGainMode(bool manual) = 0;
    virtual int setGain(int tenthDb) = 0;
    virtual int setAgc(bool on) = 0;
    virtual int setPpm(int ppm) = 0;
    virtual int setBiasTee(bool on) = 0;
    virtual int setDirectSampling(int mode) = 0;  // 0 off, 1 I branch, 2 Q branch
    virtual int setFrequency(uint64_t hz) = 0;
    virtual int setSampleRate(uint32_t rate) = 0;
    // IF filter of the tuner (Hz, 0 = automatic: follows the sample rate). Only the USB stick has
    // it: rtl_tcp has no such command in the osmocom protocol (see tuner_filter.h).
    virtual int setTunerBandwidth(uint32_t) { return -1; }
    virtual int resetBuffer() = 0;
    // Blocks and calls cb with sample buffers until cancel() or an error (< 0).
    virtual int readAsync(SampleCallback cb, void* ctx, uint32_t bufLen) = 0;
    virtual void cancel() = 0;
    // Skips the register writes of a clean shutdown when the stick is known to be dead.
    virtual void markLost() {}
    // The reader hangs in readAsync() and is left behind for good (Engine::stopStream()).
    virtual void abandon() {}
    // False once the connection is known to be broken (network source).
    virtual bool alive() { return true; }
    virtual bool isNetwork() const { return false; }
    // Samples already received but not yet handed to the Engine (socket buffer).
    virtual size_t inFlightBytes() { return 0; }
    // All bytes received from the network so far (data rate display), 0 for USB.
    virtual uint64_t bytesReceived() const { return 0; }
    // Playback of a recording: the centre frequency is that of the recording and cannot change.
    // Delivers a television channel whole (16 MS/s): a HackRF
    virtual bool wide() const { return false; }
    virtual bool fixedCenter() const { return false; }
    virtual int64_t fixedCenterHz() const { return 0; }
    // and so is its sample rate (0: a stick, any rate)
    virtual uint32_t fixedRate() const { return 0; }
    // False for a receiver without an RTL tuner (HackRF): Engine::info() names no tuner then.
    virtual bool rtlTuner() const { return true; }
    // A device that filters and decimates before it hands the samples on (HackRF) counts the
    // clipped ADC values and all values here, as they come from its ADC: the filter takes away
    // what clipped outside the band, so the engine's own count of the samples it gets would miss
    // an overload (Engine::takeLevel). The counters belong to the Engine and outlive the device.
    virtual void setLevelTap(std::atomic<uint64_t>*, std::atomic<uint64_t>*) {}
};

// Stick on the phone's USB port.
class UsbSdr : public SdrDevice {
public:
    UsbSdr(rtlsdr_dev* d, int fd) : d_(d), fd_(fd) {}  // owns fd: closed after the device
    ~UsbSdr() override;
    int tunerType() override;
    std::string describe() override;
    std::vector<int> gains() override;
    int setGainMode(bool manual) override;
    int setGain(int tenthDb) override;
    int setAgc(bool on) override;
    int setPpm(int ppm) override;
    int setBiasTee(bool on) override;
    int setDirectSampling(int mode) override;
    int setFrequency(uint64_t hz) override;
    int setSampleRate(uint32_t rate) override;
    int setTunerBandwidth(uint32_t hz) override;
    int resetBuffer() override;
    int readAsync(SampleCallback cb, void* ctx, uint32_t bufLen) override;
    void cancel() override;
    void markLost() override;
    void abandon() override;

private:
    rtlsdr_dev* d_;
    int fd_;
    int parkWrite_ = -1;  // write end of the pipe parked on fd_ by abandon()
};

// Plays a raw recording (cu8) in real time as if it came from a stick, endlessly in a loop.
// Tuning commands are accepted but change nothing; the sample rate must match the recording.
class FileSdr : public SdrDevice {
public:
    static FileSdr* open(const std::string& path, uint32_t rate, int64_t centerHz, int* err);
    ~FileSdr() override;
    int tunerType() override { return 0; }
    std::string describe() override { return "Wiedergabe " + name_; }
    std::vector<int> gains() override { return {}; }
    int setGainMode(bool) override { return 0; }
    int setGain(int) override { return 0; }
    int setAgc(bool) override { return 0; }
    int setPpm(int) override { return 0; }
    int setBiasTee(bool) override { return 0; }
    int setDirectSampling(int) override { return 0; }
    int setFrequency(uint64_t) override { return 0; }
    int setSampleRate(uint32_t rate) override { return rate == rate_ ? 0 : -1; }
    int resetBuffer() override { return 0; }
    int readAsync(SampleCallback cb, void* ctx, uint32_t bufLen) override;
    void cancel() override { stop_.store(true); }
    bool fixedCenter() const override { return true; }
    int64_t fixedCenterHz() const override { return center_; }
    uint32_t fixedRate() const override { return rate_; }
    // 0..1 position in the file
    float progress() const { return size_ ? (float)pos_.load() / (float)size_ : 0.f; }

private:
    FileSdr(FILE* f, uint64_t size, uint32_t rate, int64_t center, std::string name)
        : f_(f), size_(size), rate_(rate), center_(center), name_(std::move(name)) {}
    FILE* f_;
    uint64_t size_;
    uint32_t rate_;
    int64_t center_;
    std::string name_;
    std::atomic<bool> stop_{false};
    std::atomic<uint64_t> pos_{0};
};

// Stick served by rtl_tcp (osmocom protocol: 12-byte "RTL0" header, then raw cu8 samples;
// commands are 5 bytes: 1 byte command + 32-bit parameter, big endian).
//
// rtl_tcp streams all the time, also while the Engine has stopped streaming (mode change). If
// the app stopped reading, the server would queue up old samples and replay them later, so a
// reader thread drains the socket for the whole connection and passes data on only while
// readAsync() runs.
class TcpSdr : public SdrDevice {
public:
    // Connects and reads the header; returns the device or nullptr (*err: negative code,
    // -1 cannot connect / resolve, -2 answer is not from rtl_tcp, -3 no header: busy with another client).
    static TcpSdr* connect(const std::string& host, int port, int timeoutMs, int* err);
    ~TcpSdr() override;
    int tunerType() override { return tuner_; }
    std::string describe() override;
    std::vector<int> gains() override;
    int setGainMode(bool manual) override { return cmd(0x03, manual ? 1 : 0); }
    int setGain(int tenthDb) override { return cmd(0x04, (uint32_t)tenthDb); }
    int setAgc(bool on) override { return cmd(0x08, on ? 1 : 0); }
    int setPpm(int ppm) override;
    int setBiasTee(bool on) override { return cmd(0x0e, on ? 1 : 0); }
    int setDirectSampling(int mode) override { return cmd(0x09, (uint32_t)mode); }
    int setFrequency(uint64_t hz) override { return hz > 0xffffffffULL ? -1 : cmd(0x01, (uint32_t)hz); }
    int setSampleRate(uint32_t rate) override;
    int resetBuffer() override { return 0; }
    int readAsync(SampleCallback cb, void* ctx, uint32_t bufLen) override;
    void cancel() override;
    bool alive() override { return !dead_.load(); }
    bool isNetwork() const override { return true; }
    size_t inFlightBytes() override;
    uint64_t bytesReceived() const override { return bytesIn_.load(); }

private:
    TcpSdr(int fd, int tuner, std::string peer);
    int cmd(uint8_t c, uint32_t param);
    void readerLoop();

    int fd_;
    int tuner_;
    int ppm_ = INT_MIN;  // nothing sent yet: 0 is sent too (the server keeps the last client's correction)
    std::string peer_;
    std::atomic<bool> dead_{false}, quit_{false};
    std::mutex sendMtx_;
    std::thread reader_;

    // hand-over to readAsync(): only while active_ the reader calls cb_
    std::mutex cbMtx_;
    std::condition_variable cbCv_;
    SampleCallback cb_ = nullptr;
    void* ctx_ = nullptr;
    uint32_t bufLen_ = 16384;
    bool active_ = false;
    // samples still on their way at the old rate are dropped after a rate change
    std::atomic<int64_t> discardUntilMs_{0};
    std::atomic<uint64_t> bytesIn_{0};
};
