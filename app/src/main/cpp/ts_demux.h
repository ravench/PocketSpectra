// SPDX-License-Identifier: GPL-2.0-or-later
// MPEG transport stream (ISO/IEC 13818-1) with the service information of DVB (EN 300 468): the
// programmes, their names, and the picture and sound of one of them cut into PES packets. Takes packets
// of 188 bytes, whatever receiver they come from (DVB-S/S2, DVB-T/T2).
#pragma once
#include <cstdint>
#include <functional>
#include <map>
#include <string>
#include <vector>

class TsDemux {
public:
    // Stream types of the PMT; what comes as private data with a descriptor (type 6) gets its type here
    enum Codec : int {
        None = 0, Mpeg1Video = 1, Mpeg2Video = 2, MpegAudio = 3, AacAdts = 15, Mpeg4Video = 16, AacLatm = 17,
        H264 = 27, H265 = 36, H266 = 51, Ac3 = 129, Eac3 = 135, Opus = 256, Dts = 257, Other = 999,
    };
    static bool isVideo(int c) { return c == Mpeg1Video || c == Mpeg2Video || c == Mpeg4Video || c == H264 || c == H265 || c == H266; }
    static bool isAudio(int c) { return c == MpegAudio || c == AacAdts || c == AacLatm || c == Ac3 || c == Eac3 || c == Opus || c == Dts; }
    static const char* codecName(int c);

    struct Stream { int pid = 0, codec = None; std::string lang; };
    struct Service {
        int id = 0, pmtPid = 0, pcrPid = 0;
        std::string name, provider;
        bool pmt = false;        // its PMT has been read
        bool scrambled = false;  // conditional access announced or its packets are scrambled
        std::vector<Stream> streams;
    };
    struct Pes {
        int codec = None;
        bool video = false;
        int64_t pts = -1, dts = -1;     // 90 kHz, counted on over the wrap at 33 bits; -1: none
        std::vector<uint8_t> data;
        bool damaged = false;           // packets are missing in it
    };

    std::function<void(Pes&&)> onPes;       // of the chosen service
    std::function<void()> onService;        // another service or other streams: decoders start anew

    void reset();
    void packet(const uint8_t* p);          // 188 bytes
    void select(int id) { wanted_ = id; choose(); }   // 0: the first one with a picture that is not scrambled
    int service() const { return cur_; }
    int videoPid() const { return vPid_; }
    int audioPid() const { return aPid_; }
    int videoCodec() const { return vCodec_; }
    int audioCodec() const { return aCodec_; }
    const std::map<int, Service>& services() const { return services_; }
    const std::string& network() const { return network_; }
    uint64_t packets() const { return packets_; }
    uint64_t gaps() const { return gaps_; }            // breaks in the continuity counters
    uint64_t scrambledPackets() const { return scrambled_; }  // of the chosen service

    // text of the service information in UTF-8 (EN 300 468 annex A)
    static std::string text(const uint8_t* p, size_t n);
    static uint32_t crc32(const uint8_t* p, size_t n);
    // Picture size from the sequence parameter set of H.264 or H.265 in this access unit
    struct Size { int w = 0, h = 0, parW = 1, parH = 1; };
    static bool videoSize(int codec, const uint8_t* p, size_t n, Size* out);

private:
    struct Pid { int cc = -1; std::vector<uint8_t> sec; bool secOn = false; };
    struct Asm { Pes pes; bool on = false; size_t want = 0; std::vector<uint8_t> head; };
    void sections(int pid, Pid& s, const uint8_t* p, size_t n, bool start);
    void section(int pid, const uint8_t* p, size_t n);
    void pat(const uint8_t* p, size_t n);
    void pmt(Service& s, const uint8_t* p, size_t n);
    void sdt(const uint8_t* p, size_t n);
    void nit(const uint8_t* p, size_t n);
    void choose();
    void pes(Asm& a, int codec, bool video, const uint8_t* p, size_t n, bool start);
    void finish(Asm& a);
    int64_t unwrap(int64_t t);

    std::map<int, Pid> pids_;
    std::map<int, Service> services_;
    std::map<int, std::pair<std::string, std::string>> names_;  // SDT before the PAT
    std::map<int, uint32_t> seen_;   // CRC of the last section per PID and table
    std::string network_;
    int wanted_ = 0, cur_ = 0, vPid_ = -1, aPid_ = -1, vCodec_ = None, aCodec_ = None;
    Asm v_, a_;
    int64_t lastT_ = -1;
    uint64_t packets_ = 0, gaps_ = 0, scrambled_ = 0;
    int scrRun_ = 0;
};
