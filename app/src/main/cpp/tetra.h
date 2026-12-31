#pragma once
// TETRA downlink (V+D, pi/4-DQPSK, 18 kSym/s) as a network display: finds the bursts of a base
// station's main carrier, decodes the broadcast channels BSCH (SYNC) and BNCH (SYSINFO) and shows
// the cell's identity and its advertised services. Own implementation after ETSI EN 300 392-2
// (clauses 5, 8, 9, 18, 21). On purpose it reads nothing but these two broadcast PDUs: no call
// set-up, no addresses, no short data and no speech; with a traffic sink set (tetra_voice.h, not the
// network display) the bursts of the traffic slots are handed on. Only two kinds of block are channel-decoded:
// block 1 of a synchronization burst (always the BSCH) and the one block 2 per multiframe that the
// standard reserves for the BNCH, found by its position alone (frame 18, (MN + TN) mod 4 = 1,
// clause 9.5.2, equation 9.16, counted on from the cell's last SYNC). Every other block 2, that of
// the synchronization burst included (SCH/HD on a control channel, table 9.29), and every half slot
// of a normal burst is dropped before descrambling and decoding: they can carry any signalling.
#include <complex>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

class TetraDecoder {
public:
    using cf = std::complex<float>;
    static constexpr int kRate = 48000;     // input: complex channel samples
    static constexpr int kSymRate = 18000;
    static constexpr int kSps = 4;          // internal rate 72 kHz
    static constexpr int kSlotSyms = 255;   // 510 bits per timeslot

    struct Cell {
        bool valid = false;                 // a SYNC was decoded
        int mcc = 0, mnc = 0, colour = 0;   // network and colour code (D-MLE-SYNC, SYNC)
        int systemCode = 0;                 // edition / security generation (table 21.76)
        int sharing = 0;                    // 0 continuous, 1 carrier sharing, 2 MCCH sharing, 3 traffic carrier sharing
        int cellLoad = 0;                   // 0 unknown, 1 low, 2 medium, 3 high
        int neighbourBcast = 0;             // D-NWRK-BROADCAST: bit 1 supported, bit 0 enquiry
        bool lateEntry = false;
        int tn = 0, fn = 0, mn = 0;         // position of the last SYNC (1-based)
        bool sysinfo = false;               // a SYSINFO was decoded
        int carrier = 0, band = 0, offset = 0, duplex = 0;
        bool reverse = false;
        long long dlHz = 0;                 // main carrier (downlink), 0 = unknown
        int la = 0;                         // location area
        int bsService = 0;                  // 12 bits, table 18.26 (bit 11 = registration ... bit 0 = advanced link)
        int rxlevMin = 0, txMax = 0;        // codes (table 21.65)
        bool ccFlag = false;                // true: the 16 bits are the CCK id / static cipher key version
        int hyperframe = 0;                 // hyperframe number, only when ccFlag is false (else 0)
        int cckId = 0;                      // CCK id / key version, only when ccFlag is true (else 0)
        int sysinfoKind = 0;                // optional field flag
        int secondaryCch = 0;               // common secondary control channels on the main carrier (0-3)
        int accessParam = 0;                // ACCESS_PARAMETER code: -53 dBm in 2 dB steps
        int dlTimeout = 0;                  // RADIO_DOWNLINK_TIMEOUT code: 0 off, else n x 144 timeslots
        // security information of the extended services broadcast (optional field 11, EN 300 392-7
        // clause A.8.77): only its first three flags, nothing about keys
        bool extServices = false;           // an extended services broadcast was decoded
        bool authRequired = false;
        bool class1 = false;                // security class 1 (no air interface encryption) admitted
        bool class3 = false;                // with encryption: class 3 (true) or class 2 (false)
    };
    struct Stats {
        long syncs = 0, sysinfos = 0;       // decoded with a good CRC
        long crcErrors = 0;
        long bnchBlocks = 0;                // blocks 2 channel-decoded: only at the BNCH position
        long dropped = 0;                   // blocks 2 of the shown cell's bursts dropped undecoded by position
        long bursts = 0;                    // bursts with a matching training sequence, counted while locked
        long burstSlots = 0;                // timeslots passed while locked: the continuous downlink sends a burst in each
        long syncDue = 0, syncHit = 0;      // BSCH positions of the shown cell passed, and those whose SYNC decoded
        long bschBlocks = 0, bschBad = 0;   // BSCH blocks channel-decoded, of them with a bad CRC
        long bnchBad = 0;                   // BNCH blocks with a bad CRC (of bnchBlocks)
        float evm = 0;                      // RMS error vector magnitude of the symbols (0..1), recent bursts
        bool locked = false;                // kLockRun bursts in a row matched their training sequence
        float freqErrHz = 0;                // carrier offset seen in the training sequences
        float quality = 0;                  // mean training correlation 0..1
        char slots[5] = "----";            // last burst per timeslot: S sync, B broadcast/signalling, T traffic/full slot, - none
    };

    TetraDecoder();
    void reset();
    void feed(const cf* x, size_t n);
    // Only recognise the carrier: bursts are found and counted by their training sequences (lock,
    // bursts, burstSlots), but no block is channel-decoded at all, not even the BSCH and the BNCH
    // (the automatic voice choice, voice_auto.h, shows the type of system only). Before feed().
    void setRecogniseOnly(bool on) { recogniseOnly_ = on; }
    Cell cell() const { std::lock_guard<std::mutex> l(mtx_); return cell_; }
    Stats stats() const { std::lock_guard<std::mutex> l(mtx_); return st_; }

    // The soft bits (1..510, > 0 = 1) of every normal burst of a known cell's slots 1-17 of a frame, for
    // the speech decoder (tetra_voice.h): slot 1-4, full: one block over the whole slot, else two
    // halves. Not set (the network display): traffic is dropped as said above. Before feed().
    using TrafficSink = std::function<void(const float* soft, bool full, int slot, uint32_t ecc30, long long at)>;
    void setTrafficSink(TrafficSink s) { traffic_ = std::move(s); }
    // For Direct Mode, whose bursts tetra_dmo.h finds: the soft bits of the burst whose first symbol is
    // about at sample start of the 72 kHz signal. -1 = not all received yet, 0 = no burst there, else
    // its training sequence: 1 synchronization burst, 2 and 3 normal bursts.
    int directBurst(long long start, float soft[511]) const;
    static constexpr int kFilterDelay = 32;  // samples at 72 kHz
    long long samples72() const { return outN_; }

    // ---- building blocks, public for the host test (own transmitter) ----
    static const uint8_t kSyncSeq[38], kNormal1[22], kNormal2[22], kNormal3[22];
    static uint16_t crc16(const uint8_t* bits, int n);                 // clause 8.2.3.3, register before output
    static void scrambleSeq(uint32_t ecc30, uint8_t* p, int n);         // clause 8.2.5.2; ecc30 = e(1)..e(30) MSB first
    static void convEncode(const uint8_t* in, int k2, uint8_t* out3);   // mother 1/4 + puncturing 2/3 (k3 = k2 * 3 / 2)
    static int interleaveIndex(int i, int k, int a) { return (int)((long long)a * i % k) + 1; }  // 1-based i -> 1-based k
    // type-1 bits -> type-5 bits for BSCH (60 -> 120) or SCH/HD (124 -> 216)
    static std::vector<uint8_t> encodeBlock(const std::vector<uint8_t>& type1, uint32_t ecc30);
    static bool decodeBlock(const float* soft5, int k5, uint32_t ecc30, std::vector<uint8_t>& type1);
    static uint32_t extendedColour(int mcc, int mnc, int colour) { return ((uint32_t)mcc << 20) | ((uint32_t)mnc << 6) | (uint32_t)colour; }

private:
    void process();
    bool search();
    void burst();
    float trainCorr(long long start, const uint8_t* seq, int bitFrom, int nbits, cf* rot) const;
    void softBits(long long b0, cf rot, float soft[511]) const;
    float evm2(long long b0) const;     // squared RMS error vector magnitude of one burst
    float evmAt(long long b0, float tau) const;
    cf atFrac(double t) const;          // matched-filter output between samples (cubic interpolation)
    bool parseSync(const std::vector<uint8_t>& b, long long pos);  // true: a SYNC of the shown cell
    // A SYNC with a good CRC is only a candidate: 2^-16 of all noise blocks pass the CRC. A cell is
    // shown once a second SYNC agrees in MCC, MNC and colour code and its timeslot, frame and
    // multiframe numbers have advanced by exactly the slots that passed between the two. A shown
    // cell is dropped when no SYNC confirmed it for kCellAge.
    struct SyncSeen { bool valid = false; int mcc = 0, mnc = 0, colour = 0; long long slot = 0, pos = 0; };
    bool follows(const SyncSeen& a, const SyncSeen& b) const;
    SyncSeen cand_, last_;
    static constexpr int kLockRun = 4;
    static constexpr long long kCellAge = 10LL * 72000;  // 10 s at the internal rate
    int run_ = 0;                       // bursts in a row with a matching training sequence
    static constexpr long long kHyper = 4 * 18 * 60;  // slots per hyperframe: TN 1-4, FN 1-18, MN 1-60
    long long now_ = -1;                // slot of the current burst ((MN-1)*18 + FN-1)*4 + TN-1, -1 unknown
    bool bnchSlot() const;              // the current burst is at the BNCH position (equation 9.16)
    bool bschSlot() const;              // the current burst is at the BSCH position (frame 18, (MN + TN) mod 4 = 3)
    void parseSysinfo(const std::vector<uint8_t>& b);
    cf at(long long i) const { return y_[(size_t)i & kMask]; }
    cf diff(long long i) const { return at(i) * std::conj(at(i - kSps)); }

    static constexpr size_t kRing = 1 << 14, kMask = kRing - 1;
    std::vector<float> h_;              // RRC at 144 kHz (interpolation by 3, decimation by 2)
    std::vector<cf> in_;                // 48 kHz input history (ring)
    long long inN_ = 0;                 // input samples written
    long long outN_ = 0;                // 72 kHz samples produced
    std::vector<cf> y_;                 // 72 kHz matched-filter output (ring)
    long long scan_ = 0;                // next search position
    long long burst_ = -1;              // sample of symbol 1 of the next burst, -1 = searching
    int misses_ = 0, slotTn_ = 0;       // timeslot counter after a SYNC (1..4, 0 unknown)
    float qAvg_ = 0;
    float evmPow_ = -1;                 // mean of EVM^2 over recent bursts, -1 none yet
    mutable std::mutex mtx_;
    Cell cell_;
    bool recogniseOnly_ = false;
    TrafficSink traffic_;
    Stats st_;
};
