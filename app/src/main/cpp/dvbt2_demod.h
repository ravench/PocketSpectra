// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// Second half of the DVB-T2 receiver: the carriers of a symbol to cells, L1-post, the PLP's cells
// through the time deinterleaver, and (on worker threads) FEC blocks to transport stream packets.
#include "dvb_fec.h"
#include "dvbt2_rx.h"
#include "dvbt2_sync.h"
#include <condition_variable>
#include <deque>
#include <map>
#include <thread>

namespace dvb::t2 {

// An equalised cell: I and Q (1 / 8192), the channel's quality in 1/16 octaves of its SNR
struct Cell { int16_t i, q; uint16_t c, spare; };
static_assert(sizeof(Cell) == 8);
constexpr float kCellScale = 8192;
constexpr int kCsiBase = (127 - 10) << 4;   // 2^-10 is 0

// Soft bits of one dimension of a constellation, exact, as a table
class SoftTable {
public:
    static const SoftTable& get(int mod);
    static constexpr int kY = 512, kC = 64;
    int bits;                               // per dimension
    float toIndex;                          // from Cell units
    const uint32_t* row(int c) const { return &t_[(size_t)(std::min(std::max(c >> 2, 0), kC - 1) * kY)]; }
    int index(int y) const { const int v = (int)((float)y * toIndex + kY / 2); return v < 0 ? 0 : v > kY - 1 ? kY - 1 : v; }
private:
    explicit SoftTable(int mod);
    std::vector<uint32_t> t_;
};

struct PlpCode {                            // all a worker has to know
    int mod = 0, rate = 0, cells = 0, stream = 0;  // stream 0: the PLP, 1: its common PLP
    bool shortFrame = false, rotated = false;
    const LdpcCode* ldpc = nullptr;
    const BchCode* bch = nullptr;
    const uint16_t* bitsAt = nullptr;
    const uint16_t* cellAt = nullptr;
};

struct TiBlock {
    std::shared_ptr<const PlpCode> code;
    int blocks = 0;                         // FEC blocks
    std::vector<uint16_t> shifts;           // of the cell interleaver
    std::vector<Cell> cells;
};

class Decoder {
public:
    ~Decoder() { stop(); }
    void start(int threads);
    void stop();
    void wait();                            // until all is out
    // false: too much is waiting, thrown away
    bool push(std::shared_ptr<TiBlock> b);
    void gap(int stream);                   // blocks are missing here
    void restart();                         // another PLP or station follows
    std::atomic<int> maxIterations{25};
    std::function<void(const uint8_t*, size_t)> onTs;
    struct Counts { uint64_t blocks = 0, bad = 0, packets = 0, iterations = 0; double error = 0, cells = 0, failing = 1; bool hem = false; };
    Counts counts() const { std::lock_guard<std::mutex> lk(outMx_); return counts_; }
    void constellation(std::vector<cf>& out) const { std::lock_guard<std::mutex> lk(outMx_); out = seen_; }
    void clearCounts() { std::lock_guard<std::mutex> lk(outMx_); counts_ = Counts(); }
    std::shared_ptr<TiBlock> blank();
    double seconds[3] = {0, 0, 0};          // soft bits, LDPC, the rest

private:
    struct Work {
        LdpcDecoder ldpc;
        std::vector<int8_t> llr;
        std::vector<uint8_t> bits;
        std::vector<Cell> cells;
        std::vector<cf> seen;
        double error = 0; int count = 0;
        double seconds[3] = {0, 0, 0};
    };
    struct Out { int stream = 0; bool ok = false, gap = false, restart = false; int iterations = 0; double error = 0; int cells = 0; int kbch = 0; std::vector<uint8_t> bits; std::vector<cf> seen; };
    struct Job { std::shared_ptr<TiBlock> b; int r = 0; uint64_t seq = 0; };
    void loop();
    void mark(Out&& o);
    void run(const Job& j, Work& w);
    void soft(const TiBlock& b, int r, Work& w);
    void finish(uint64_t seq, Out&& o);
    void deliver(Out& o);
    void bbframe(int stream, const std::vector<uint8_t>& bits, int kbch);
    void packet(int stream, const uint8_t* p);

    std::vector<std::thread> th_;
    std::mutex mx_;
    std::condition_variable cv_, idle_;
    std::deque<Job> q_;
    int busy_ = 0;
    bool stop_ = false;
    uint64_t seqIn_ = 0;
    Work own_;
    mutable std::mutex outMx_;
    std::map<uint64_t, Out> done_;
    uint64_t seqOut_ = 0;
    Counts counts_;
    std::vector<cf> seen_;
    // BBFRAMEs to packets, by stream
    struct Unframe { BbDeframer normal; std::vector<uint8_t> up; size_t have = 0; bool synced = false; } un_[2];
    std::deque<std::array<uint8_t, 188>> common_;
    std::vector<uint8_t> ts_;
    int sinceNull_ = 0;
    std::mutex poolMx_;
    std::vector<std::shared_ptr<TiBlock>> pool_;
    friend class Demod;
};

class Demod {
public:
    Demod();
    void symbol(const Symbol& s);
    void reset(bool fresh = false);         // fresh: the counts too
    Decoder fec;
    std::atomic<int> want{-1};              // PLP id
    std::atomic<bool>* readPre = nullptr;
    void status(DvbT2Rx::Status& s) const;
    double seconds[2] = {0, 0};             // channel, cells

private:
    struct Stream {                         // the PLP or its common PLP
        int index = -1;                     // in the L1 loop
        L1Plp cfg;
        std::shared_ptr<PlpCode> code;
        std::vector<std::shared_ptr<TiBlock>> ti;   // of the interleaving frame
        int perFrame = 0;                   // cells
        int64_t at = 0, total = 0;          // cells written
        size_t block = 0;
        int col = 0, row = 0, cols = 0, rows = 0;
        std::vector<uint32_t> colBase;
        int part = 0;                       // frames of the interleaving frame seen
        bool live = false;
    };
    struct Slice { int from, to, stream; };
    void begin(const Symbol& s);
    void preamble(const Symbol& s);
    void data(const Symbol& s);
    void drain(int upTo);
    void one(int l);
    void deal(int l, int first);
    void layout();
    void choose();
    bool setStream(int st, const L1Plp& p);
    void openFrame(int st);
    void write(Stream& t, const uint16_t* k, int n);
    bool openTi(Stream& t);
    void post();
    void giveUp(int st);

    std::shared_ptr<const FrameInfo> f_;
    const FrameMap* m_ = nullptr;
    uint64_t lastNumber_ = 0;
    Interpolator ipP2_, ip_;
    int pilots_ = 0;                        // pilot bearing carriers
    // channel at the pilots: [slot][carrier], a slot per symbol, the last one P2
    struct Col { int l = -1; std::vector<float> r, i; };
    std::vector<Col> col_;
    Col p2Col_, fcCol_;
    std::vector<std::vector<float>> ringR_, ringI_;     // carriers of the symbols waiting
    std::vector<float> rot_;                            // their common phases
    int got_ = 0, done_ = 0;
    float noise_ = 0;                       // of a carrier
    float power_ = 1;                       // |H|^2, mean
    std::vector<float> hr_, hi_, tr_, ti_;
    std::vector<Cell> cell_;
    std::vector<std::vector<Cell>> p2Cells_;
    L1Post post_;
    bool postOk_ = false;                   // post_ was ever read since the last change
    int l1Cells_ = 0;
    std::vector<Slice> slices_;
    size_t slice_ = 0;
    int address_ = 0;
    bool shape_ = false;                    // slices_ hold for this frame
    Stream st_[2];
    int chosen_ = -2;
    mutable std::mutex mx_;
    DvbT2Rx::Status s_;
    double period_ = 0;
};

}  // namespace dvb::t2
