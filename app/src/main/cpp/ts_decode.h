// SPDX-License-Identifier: GPL-2.0-or-later
// Decoders for the streams of a television programme that run in software on every device: MPEG
// audio (layers I to III, mpg123), AAC with SBR and PS (faad2; both libraries come with welle.io)
// and MPEG-1/2 video (libmpeg2). They take what the transport stream demultiplexer (ts_demux.h)
// cuts out of the PES packets and know nothing of the way it was received.
#pragma once
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <vector>

// The numbers are those of the stream types in the PMT (ISO/IEC 13818-1)
class TsAudio {
public:
    enum Codec : int { None = 0, MpegAudio = 3, AacAdts = 15, AacLatm = 17 };
    TsAudio();
    ~TsAudio();
    // interleaved stereo, -1..1
    std::function<void(const float* stereo, size_t frames, int rate)> onPcm;
    void reset();
    void feed(int codec, const uint8_t* p, size_t n);
    int rate() const { return rate_; }
    int channels() const { return channels_; }
    uint64_t errors() const { return errors_; }
private:
    void mpeg(const uint8_t* p, size_t n);
    void adts();
    void latm();
    bool config(const uint8_t* asc, size_t n);
    void aac(const uint8_t* p, size_t n);
    int codec_ = None, rate_ = 0, channels_ = 0;
    uint64_t errors_ = 0;
    void* mp_ = nullptr;     // mpg123_handle
    void* faad_ = nullptr;
    std::vector<uint8_t> buf_, asc_;
    int flex_ = -1;          // LATM frame length type 0 seen
    std::vector<float> pcm_;
};

class Mpeg2Video {
public:
    Mpeg2Video() = default;
    ~Mpeg2Video();
    void reset();
    // one PES payload and its time (90 kHz, -1 none)
    void feed(const uint8_t* p, size_t n, int64_t pts);
    struct Size { int w = 0, h = 0, parW = 1, parH = 1; };
    Size size() const;
    // The newest picture due at time now: true with argb filled; those before it are dropped.
    bool picture(int64_t now, std::vector<uint32_t>& argb, Size* s, int64_t* pts);
    size_t waiting() const;
private:
    struct Pic { Size s; int cw, ch; int64_t pts; std::vector<uint8_t> yuv; };
    void show(const struct mpeg2_info_s* i);
    mutable std::mutex mtx_;
    struct mpeg2dec_s* dec_ = nullptr;
    std::deque<Pic> q_;
    Size size_;
    int64_t last_ = -1;
    int64_t step_ = 3600;
};
