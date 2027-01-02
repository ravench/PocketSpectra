// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// What a DVB-T2 frame looks like (ETSI EN 302 755): which carrier of which symbol holds a pilot, a
// data cell or nothing, the interleavers, and the L1 signalling. No signal processing here.
#include <cstdint>
#include <string>
#include <vector>

namespace dvb::t2 {

enum Gi : int { G1_32 = 0, G1_16, G1_8, G1_4, G1_128, G19_128, G19_256, kGis };  // table 22
int guardLength(int gi, int n);
const char* guardName(int gi);

// The parameters that decide the shape of a frame.
struct Mode {
    int log2n = 15;       // FFT size
    int gi = G1_128;
    int pp = 7;           // pilot pattern 1..8
    bool ext = false;     // extended carrier mode
    bool miso = false;
    bool tr = false;      // carriers reserved against peaks in the data symbols
    int lf = 60;          // symbols of a frame without P1
    bool operator==(const Mode& o) const {
        return log2n == o.log2n && gi == o.gi && pp == o.pp && ext == o.ext && miso == o.miso && tr == o.tr && lf == o.lf;
    }
};

struct Pilot { uint16_t k; float a; };  // carrier, amplitude with the sign of the PRBS

struct SymbolMap {
    std::vector<uint16_t> cell;   // the carrier of data cell p, frequency interleaving undone
    std::vector<Pilot> pilots;    // all of the symbol, rising
};

class FrameMap {
public:
    explicit FrameMap(const Mode& m);
    Mode mode;
    int n, g, ts;              // samples: FFT, guard interval, both
    int kTot, kExt, np2;
    int dx, dy;                // pilot pattern
    int dxP2;                  // pilots of P2 every so many carriers
    bool closing;              // the last symbol is a frame closing symbol
    int cP2, cData, nFc, cFc;  // cells per symbol
    int dataSymbols() const { return mode.lf - np2; }
    const SymbolMap& map(int l) const {
        if (l < np2) return p2_[l & 1];
        if (closing && l == mode.lf - 1) return fc_;
        return data_[(size_t)(l % dy)];
    }
    int cells(int l) const { return l < np2 ? cP2 : closing && l == mode.lf - 1 ? cFc : cData; }
    // sign of symbol l (frame level PN sequence)
    static float pn(int l);
    // scattered pilots: the pilot bearing carriers j * dx with j % dy == phase(l)
    int phase(int l) const { return (l + kExt / dx) % dy; }
private:
    void finish(SymbolMap& m, const std::vector<uint8_t>& used, int l) const;
    SymbolMap p2_[2], fc_;
    std::vector<SymbolMap> data_;
};

int p2Symbols(int log2n);
int carriers(int log2n, bool ext);
int extCarriers(int log2n);             // added on each side
const std::vector<int8_t>& prbs();      // +-1 per carrier of the extended mode
bool closingSymbol(int log2n, int gi, int pp, bool miso);

// ---- cells and bits of a FEC block ---------------------------------------------------------------

enum Mod : int { kQpsk = 0, kQam16, kQam64, kQam256, kBpsk };
int modBits(int mod);
const char* modName(int mod);
// L0 of the cell interleaver (6.4) and the shift of FEC block r
const std::vector<uint16_t>& cellPermutation(int cells);
std::vector<uint16_t> cellShifts(int cells, int blocks);
// for bit e of cell q of a FEC block: its place in the LDPC codeword, at [q * bits + e]
const std::vector<uint16_t>& bitPermutation(bool shortFrame, int mod, int rate);

// ---- L1 signalling -------------------------------------------------------------------------------

struct L1Pre {
    int type = 0; bool bwtExt = false; int s1 = 0, s2 = 0; bool repetition = false;
    int gi = 0, papr = 0, l1Mod = 0, l1Cod = 0, l1Fec = 0, postSize = 0, postInfo = 0, pp = 0;
    int txId = 0, cellId = 0, networkId = 0, systemId = 0, t2Frames = 0, dataSymbols = 0, regen = 0;
    bool extension = false; int numRf = 0, rfIdx = 0, version = 0; bool scrambled = false, baseLite = false;
};

struct L1Plp {
    int id = 0, type = 0, payload = 0, group = 0, firstFrame = 0, cod = 0, mod = 0;
    bool rotation = false; int fec = 0, blocksMax = 0, interval = 1, ilLength = 0; bool ilType = false;
    bool inbandA = false, inbandB = false; int mode = 0; bool isStatic = false;
    int start = 0, blocks = 0;             // this frame
    int nextStart = 0, nextBlocks = 0;     // the next one, when repeated
};

struct L1Post {
    int subSlices = 1, frame = 0, subSliceInterval = 0, type2Start = 0, change = 0;
    int nextFrame = -1, nextInterval = 0;  // -1: not sent
    int64_t fefLength = 0; int fefInterval = 0;
    std::vector<uint32_t> hz;
    std::vector<L1Plp> plp;
};

constexpr int kL1PreCells = 1840;
// Soft values as LdpcDecoder takes them (positive = 0). false: not decoded.
bool decodeL1Pre(const int8_t* llr, L1Pre& out);
struct L1PostSize { int blocks, sig, post, punc; };  // FEC blocks, bits of each: information, sent, left out
L1PostSize l1PostSize(int infoBits, int modBits, int np2);
// llr: L1Pre::postSize cells of modBits each, in cell order
bool decodeL1Post(const L1Pre& pre, const int8_t* llr, int np2, L1Post& out);

}  // namespace dvb::t2
