// SPDX-License-Identifier: GPL-2.0-or-later
// Plays a transport stream: takes packets of 188 bytes from any receiver (DVB-S/S2, DVB-T/T2) and gives
//   sound     decoded, at the time it belongs to the picture (onAudio)
//   pictures  MPEG-1/2 decoded here (picture()); H.264 and H.265 as access units with their time
//             for the platform's decoder (videoUnit())
// There is no control over the sender, so the player's clock follows the stream: a picture is shown
// as long after its time stamp as the latest of the recent ones needed to get here. That covers every
// mux delay and the bursts of long frames at low symbol rates by itself.
#pragma once
#include "common.h"
#include "ts_decode.h"
#include "ts_demux.h"
#include <atomic>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <thread>

class TsPlayer {
public:
    // interleaved stereo; called from the player's thread in the pace of the clock
    std::function<void(const float* stereo, size_t frames, int rate)> onAudio;

    ~TsPlayer() { stop(); }
    void start();
    void stop();                               // ends the thread and forgets the stream
    void restart();                            // another signal: forgets the stream, keeps running
    void feed(const uint8_t* packets, size_t n);   // n packets of 188 bytes; from one thread at a time
    void select(int service);                  // 0: the first one with a picture

    // Fields separated by 0x1F: packets, breaks, scrambled packets, bit/s of what came in, service,
    // network, picture codec, width, height, pixel aspect w, h, pictures/s, sound codec, its rate,
    // channels, errors of the sound; then for each service after 0x1E: id, name, provider, scrambled,
    // picture codec, sound codec.
    std::string state();

    // Monotonic time in ns (steady_clock, Android's System.nanoTime()) of a time stamp
    int64_t showAt(int64_t pts) const { return off_.load() + pts * 100000 / 9; }

    // The next access unit of H.264 or H.265 for the platform's decoder; the first one after a start or a
    // gap carries the parameter sets. Returns its size, 0: none, -size: max is too small for it.
    // key: 1 with parameter sets, 2 also the first after a gap
    struct Unit { int codec = 0; int64_t pts = 0; int key = 0; TsDemux::Size size; };
    long videoUnit(uint8_t* out, size_t max, Unit* u);
    // MPEG-1/2: the picture due now, when there is a new one
    bool picture(std::vector<uint32_t>& argb, Mpeg2Video::Size* s);

private:
    struct Chunk { int64_t pts; int rate; std::vector<float> pcm; };
    struct Coded { int codec; int64_t pts; bool key; TsDemux::Size size; std::vector<uint8_t> data; };
    void loop();
    void pes(TsDemux::Pes&& p);
    void arrived(int64_t pts, int64_t leadNs);
    void flush();
    static int64_t nowNs();

    static constexpr int64_t kAudioLead = 200000000;   // AudioOut buffers this much
    static constexpr int64_t kMargin = 100000000;

    SpscRing<uint8_t> ring_{1 << 22};
    std::thread thread_;
    std::atomic<bool> run_{false}, forget_{false};
    std::mutex waitMtx_;
    std::condition_variable wait_;

    // player's thread
    TsDemux demux_;
    TsAudio audio_;
    std::deque<Chunk> pcm_;
    int64_t aNext_ = -1;
    std::deque<Coded> soft_;                      // MPEG-1/2 units not decoded yet
    std::deque<std::pair<int64_t, int64_t>> late_;   // (time, greatest lateness within half a second)
    int64_t lastCand_ = 0, slewT_ = 0;
    int64_t lastPts_ = -1;

    std::atomic<int64_t> off_{0};
    std::atomic<int> wanted_{0};
    Mpeg2Video mpeg2_;

    mutable std::mutex mtx_;                      // what follows
    std::deque<Coded> units_;
    size_t unitBytes_ = 0;
    bool needKey_ = true;
    TsDemux::Size size_;
    std::string tables_, codecs_;
    uint64_t pics_ = 0, picsAt_ = 0, bytesIn_ = 0, bytesAt_ = 0;
    int64_t rateT_ = 0;
    float fps_ = 0;
    int bitrate_ = 0;
};
