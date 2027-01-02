// SPDX-License-Identifier: GPL-2.0-or-later
// The automatic choice of the digital voice mode (voice_auto.h) as the app runs it: u8 I/Q at
// 240 kS/s -> AnalogRx NFM (12.5 kHz while detecting, then the filter of the mode found, as
// Radio.kt sets it) -> VoiceAuto with every voice decoder and the network displays.
//   - each mode alone (DMR repeater and late entry, dPMR, NXDN48, NXDN96, D-STAR, YSF, M17): Auto
//     picks it and never another mode (the cross-mode matrix), its decoder reports the call,
//   - D-STAR and YSF speech (kept outside AnalogRx, as jni.cpp's sinks): through VoiceAuto::speaks
//     only once Auto picked that mode, the synthesis started afresh then; silent while it searches,
//   - noise, analog FM speech, an unmodulated carrier: nothing,
//   - TETRA main carrier, TETRA Direct Mode, Tetrapol, P25: the system type, no voice mode, silent,
//   - a sequence of different modes on one channel: each one in turn,
//   - NXDN alone (the manual NXDN choice): the rate of each signal,
//   - the narrow filter of the 6.25 kHz modes against the plain 12.5 kHz discriminator,
//   - the FM fallback of Auto: speech-like analogue FM (with and without a CTCSS tone, which is
//     shown) plays as FM; continuous 2FSK and 4FSK of no known protocol, data bursts on a carrier,
//     every voice mode and TETRA, Tetrapol and P25 never do; FM, DMR and FM again on one channel are
//     each handled in turn, a DMR signal right after FM (the carrier stays) takes over; a manual
//     choice never plays FM,
//   - the computing cost of detecting against one decoder.
// Arguments: the DMR recordings of tests/dmr/dmr_test --samples (repeater, late entry).
#include "netid_signals.h"
#include "nxdn_tx.h"
#include "p25_tx.h"
#include "p25_ldus.h"
#include "p25_voice.h"
#include "p25p2_tx.h"
#include "tetrapol_tx.h"
#include "tetra_dmo_tx.h"
#include "tetra_voice.h"
#include "tetra_voice_tx.h"
#include "voice_auto.h"
#include <chrono>
#include <map>
#include <set>

static std::mt19937 rng(11);
static const char* const kKind[] = {"DMR", "dPMR", "NXDN48", "NXDN96", "D-STAR", "YSF", "M17", "P25", "TETRA"};
static const char* const kSys[] = {"TETRA", "TETRA DMO", "Tetrapol", "P25"};
static constexpr unsigned kAll = (1u << VoiceAuto::kKinds) - 1;
static constexpr unsigned kAuto = kAll | VoiceAuto::kNetworks | VoiceAuto::kFm;  // as the app runs Auto

struct Heard {
    std::vector<int> kinds, systems;     // after every block
    std::set<int> kindSet, sysSet;
    size_t events[VoiceAuto::kKinds] = {};
    double firstAt = -1;                  // s until the first mode or system
    float peak = 0;                       // loudest output sample
    float dmoRate = 0;
    std::vector<float> kappa, share;      // the pre-check per block
    double seconds = 0;
    std::vector<bool> fm;                 // FM played after every block
    double fmAt = -1;                     // s until FM first played
    float fmPeak = 0, otherPeak = 0;      // loudest output while FM played / otherwise
    std::vector<float> blockPeak;         // loudest output of every block
    float depthMax = 0, kurtMax = 0;      // the FM speech check, highest values measured
    std::vector<float> kurts;             // the kurtosis whenever it was measured
    std::vector<float> quiets;            // the carrier's quieting (dB) whenever it was measured
    int ctcss = -1;                       // the CTCSS tone heard at the end (index)
    int dcs = 0;                          // the DCS code heard at the end
    std::vector<TetraVoice::Event> tetra;
    int tetraFrames = 0;                  // TETRA speech played, 20 ms each
    int fmBlocksAfter(size_t b) const;    // blocks with FM from block b on
};

// u8 I/Q -> the app's receiver with the automatic choice (mask); the channel filter follows what
// was found as in the app
// each: called after every block (i = its first byte) to act as the app does (retune, set the filter)
static Heard listen(const std::vector<uint8_t>& cu8, unsigned mask = kAuto, bool narrowPath = true,
                    const std::function<void(DstarDecoder&, YsfDecoder&, P25VoiceDecoder&, P25Phase2Decoder&, VoiceAuto&)>& sinks = nullptr,
                    const std::function<void(AnalogRx&, VoiceAuto&, size_t)>& each = nullptr) {
    AudioOut ao;
    AnalogRx rx(ao);
    DstarDecoder ds;
    YsfDecoder ys;
    M17Decoder m17;
    TetraDecoder te;
    TetrapolDecoder tp;
    P25Decoder p25;
    P25VoiceDecoder p25v;
    P25Phase2Decoder p25p2;
    TetraVoice tv;
    VoiceAuto va;
    va.setNarrowPathForTest(narrowPath);
    rx.setInputRate(AnalogRx::kNarrowRate);
    rx.setOffset(kOff);
    int bw = 12500;
    rx.setDemod(Demod::NFM, bw);
    rx.setSquelch(-200.f);
    VoiceAuto::Decoders d;
    d.dmr = &rx.dmr; d.dpmr = &rx.dpmr; d.nxdn48 = &rx.nxdn; d.nxdn96 = &rx.nxdnHi;
    d.dstar = &ds; d.ysf = &ys; d.m17 = &m17; d.tetra = &te; d.tetrapol = &tp; d.p25 = &p25; d.p25Voice = &p25v; d.p25Phase2 = &p25p2; d.tetraVoice = &tv;
    va.start(mask, d);
    Heard h;
    tv.setVoiceSink([&](const float* pcm, bool first) {
        if (!va.speaks(VoiceAuto::TetraTalk, first)) return;
        h.tetraFrames++;
        float x[160];
        for (int i = 0; i < 160; i++) x[i] = pcm[i] / 8;
        rx.voicePcm(1, x);
    });
    if (sinks) sinks(ds, ys, p25v, p25p2, va);
    rx.setVoiceAuto([&](const cf* pre, const cf* chan, const float* disc, size_t n, int hz, bool carrier) { va.feed(pre, chan, disc, n, hz, carrier); },
                    [&](int k) { return va.plays(k); }, [&] { return va.fm(); });
    int lastKind = -1, lastSys = VoiceAuto::NoSystem;
    const size_t block = 16384;
    for (size_t i = 0; i < cu8.size(); i += block) {
        const bool fmBefore = va.fm();  // the receiver decides on its output before it feeds the block
        const size_t was = ao.L.size();
        rx.onSamples(cu8.data() + i, std::min(block, cu8.size() - i));
        float bp = 0;
        for (size_t j = was; j < ao.L.size(); j++) bp = std::max(bp, std::fabs(ao.L[j]));
        (fmBefore ? h.fmPeak : h.otherPeak) = std::max(fmBefore ? h.fmPeak : h.otherPeak, bp);
        h.blockPeak.push_back(bp);
        const VoiceAuto::State st = va.state();
        h.fm.push_back(st.fm);
        if (st.fm && h.fmAt < 0) h.fmAt = (double)(i + block) / 2 / kFs;
        h.depthMax = std::max(h.depthMax, va.lastFmDepth());
        h.kurtMax = std::max(h.kurtMax, va.lastFmKurtosis());
        if (va.lastFmKurtosis() > 0) h.kurts.push_back(va.lastFmKurtosis());
        if (va.lastFmQuiet() != 0) h.quiets.push_back(va.lastFmQuiet());
        h.kinds.push_back(st.kind);
        h.systems.push_back(st.system);
        if (st.kind >= 0) h.kindSet.insert(st.kind);
        if (st.system >= 0) h.sysSet.insert(st.system);
        if (h.firstAt < 0 && (st.kind >= 0 || st.system >= 0)) h.firstAt = (double)(i + block) / 2 / kFs;
        h.dmoRate = std::max(h.dmoRate, st.dmoPerSecond);
        h.kappa.push_back(va.lastKappa());
        h.share.push_back(va.lastInChannel());
        // as Radio.onVoiceFound: another mode or system (not FM starting or ending) sets the filter again
        if (st.kind != lastKind || st.system != lastSys) {
            bw = st.kind >= 0 ? VoiceAuto::filterHz(st.kind) : 12500;
            rx.setDemod(Demod::NFM, bw);
            lastKind = st.kind;
            lastSys = st.system;
        }
        if (each) each(rx, va, i);
        h.events[VoiceAuto::Dmr] += rx.dmr.poll().size();
        h.events[VoiceAuto::Dpmr] += rx.dpmr.poll().size();
        h.events[VoiceAuto::Nxdn48] += rx.nxdn.poll().size();
        h.events[VoiceAuto::Nxdn96] += rx.nxdnHi.poll().size();
        h.events[VoiceAuto::Dstar] += ds.poll().size();
        h.events[VoiceAuto::Ysf] += ys.poll().size();
        h.events[VoiceAuto::M17] += m17.poll().size();
        h.events[VoiceAuto::P25Voice] += p25v.poll().size() + p25p2.poll().size();
        for (auto& e : tv.poll()) { h.events[VoiceAuto::TetraTalk]++; h.tetra.push_back(e); }
    }
    for (float v : ao.L) h.peak = std::max(h.peak, std::fabs(v));
    h.seconds = (double)cu8.size() / 2 / kFs;
    h.ctcss = rx.heardCtcss();
    h.dcs = rx.heardDcs();
    return h;
}
static int fmBlocks(const Heard& h) { return (int)std::count(h.fm.begin(), h.fm.end(), true); }
int Heard::fmBlocksAfter(size_t b) const { return b >= fm.size() ? 0 : (int)std::count(fm.begin() + (long)b, fm.end(), true); }
// the share of v below x
static float share(std::vector<float> v, float x) { return v.empty() ? 0.f : (float)std::count_if(v.begin(), v.end(), [&](float a) { return a < x; }) / (float)v.size(); }
static float percentile(std::vector<float> v, float p) {
    if (v.empty()) return 0;
    std::sort(v.begin(), v.end());
    return v[(size_t)(p * (float)(v.size() - 1))];
}

// the signals of the test tree, as deviation at kFs
static std::vector<double> nxdnDev(bool nxdn96) {
    nxdntx::Call c;
    c.mode = nxdn96 ? 2 : 0;
    c.superframes = 4;
    std::vector<nxdntx::Frame> sent;
    std::vector<int> sym;
    nxdntx::randomSymbols(sym, 50, rng);
    auto s = nxdntx::call(c, nxdn96, rng, sent);
    sym.insert(sym.end(), s.begin(), s.end());
    const int baud = nxdn96 ? 4800 : 2400;
    return nxdntx::deviation(sym, kFs, baud, nxdn96 ? 800 : 350);
}
static std::vector<double> p25Dev() {
    p25tx::Carrier c;
    c.rng.seed(rng());
    p25tx::SiteCfg cfg;
    auto bc = p25tx::broadcasts(cfg);
    for (int t = 0; t < 50; t++) {
        std::vector<std::vector<uint8_t>> blocks;
        for (int i = 0; i < 3; i++) blocks.push_back(bc[(size_t)(3 * t + i) % bc.size()]);
        c.tsdu(cfg.nac, blocks);
    }
    return p25tx::c4fm(c.d, kFs);
}
// voice: the test pattern printed in TIA-102.CAAA-E, LDU1 and LDU2 in turn
static std::vector<double> p25VoiceDev() {
    p25tx::Dibits d;
    for (int i = 0; i < 24; i++)
        for (const char* h = i % 2 ? kTone2 : kTone1; *h; h++) {
            const int v = *h <= '9' ? *h - '0' : *h - 'A' + 10;
            d.push_back((uint8_t)(v >> 2));
            d.push_back((uint8_t)(v & 3));
        }
    return p25tx::c4fm(d, kFs);
}
// phase 2: a call in one time slot; not a constant envelope, so as I/Q
static std::vector<uint8_t> p25Phase2Iq(float noise, std::mt19937& g) {
    P25P2Tx t(0xBEE00, 0x4A2, 0x3A1);
    t.begin(0, 0x80, 0, t.speech(180));
    t.run(100);
    const auto x = t.signal();
    std::normal_distribution<float> nd(0, noise);
    std::vector<uint8_t> cu8;
    const size_t up = kFs / 48000;
    for (size_t i = 0; i < x.size() * up; i++) {
        const float r = (float)(i % up) / (float)up;
        const auto z = 0.6f * (x[i / up] * (1 - r) + x[std::min(i / up + 1, x.size() - 1)] * r) * std::polar(1.f, (float)(2 * M_PI * std::fmod((double)kOff * (double)i / kFs, 1.0)));
        for (float v : {z.real(), z.imag()}) cu8.push_back((uint8_t)std::clamp((int)lrint(127.4 + 100 * (v + nd(g))), 0, 255));
    }
    return cu8;
}
static std::vector<double> tetrapolDev() {
    tptx::ControlChannel cc;
    cc.frames(300, 0);
    return tptx::gmsk(cc.bits, kFs);
}
// analog FM speech: a few tones moving like a voice, 3 kHz peak deviation, a CTCSS tone
static std::vector<double> analogDev(double seconds) {
    std::vector<double> d((size_t)(seconds * kFs));
    for (size_t i = 0; i < d.size(); i++) {
        const double t = (double)i / kFs, env = 0.5 + 0.5 * std::sin(2 * M_PI * 3.1 * t);
        d[i] = 2500 * env * (0.5 * std::sin(2 * M_PI * (420 + 80 * std::sin(2 * M_PI * 1.3 * t)) * t) + 0.3 * std::sin(2 * M_PI * 1250 * t) +
                             0.2 * std::sin(2 * M_PI * 2400 * t)) + 300 * std::sin(2 * M_PI * 88.5 * t);
    }
    return d;
}
static std::vector<double> silence(double seconds) { return std::vector<double>((size_t)(seconds * kFs), 0.0); }
// speech-like FM: glottal pulses (pitch 100-220 Hz) through three formants that move with every
// syllable, syllables of 0.12-0.37 s with pauses between them, pre-emphasis, a limiter at the peak
// deviation and the transmitter's 3 kHz lowpass; a CTCSS tone or a DCS code of ctcssDev Hz beside it
static std::vector<double> speechDev(double seconds, double peak, double ctcss = 0, double ctcssDev = 0, int dcs = 0) {
    const size_t n = (size_t)(seconds * kFs);
    std::uniform_real_distribution<double> u(0, 1);
    auto res = [](double in, double f, double bw, double* st) {
        const double r = exp(-M_PI * bw / kFs), th = 2 * M_PI * f / kFs;
        const double y = in + 2 * r * cos(th) * st[0] - r * r * st[1];
        st[1] = st[0];
        st[0] = y;
        return y * (1 - r);
    };
    double s1[2] = {}, s2[2] = {}, s3[2] = {}, ph = 0, f0 = 130, syl = 0, len = 0.2, prev = 0, f1 = 600, f2 = 1500, f3 = 2500;
    bool talk = true;
    std::vector<double> raw(n);
    for (size_t i = 0; i < n; i++) {
        syl += 1 / kFs;
        if (syl > len) {
            syl = 0;
            talk = u(rng) > 0.25;
            len = talk ? 0.12 + 0.25 * u(rng) : 0.08 + 0.3 * u(rng);
            f1 = 300 + 500 * u(rng); f2 = 900 + 1400 * u(rng); f3 = 2200 + 800 * u(rng); f0 = 100 + 120 * u(rng);
        }
        ph += f0 / kFs;
        double g = 0.02 * (u(rng) - 0.5);
        if (ph >= 1) { ph -= 1; g += 1; }
        const double v = (talk ? sin(M_PI * syl / len) : 0) * (res(g, f1, 80, s1) + 0.5 * res(g, f2, 120, s2) + 0.25 * res(g, f3, 200, s3));
        raw[i] = v - 0.9 * prev;
        prev = v;
    }
    double rms = 0;
    for (double v : raw) rms += v * v;
    rms = sqrt(rms / (double)n);
    std::vector<double> d(n);
    double a = 0, b = 0;
    const double k = 1 - exp(-2 * M_PI * 3000 / kFs);
    for (size_t i = 0; i < n; i++) {
        a += k * (std::clamp(raw[i] / rms * peak * 0.25, -peak, peak) - a);
        b += k * (a - b);
        d[i] = b + ctcssDev * sin(2 * M_PI * ctcss * (double)i / kFs);
    }
    if (dcs) {  // a DCS code instead: NRZ at 134.4 bit/s, LSB first, lowpassed as a transmitter does
        const uint32_t w = ToneSquelch::encode(dcs, false);
        double lp = 0;
        for (size_t i = 0; i < n; i++) {
            const int bit = (int)((double)i * ToneSquelch::kDcsBaud / kFs) % 23;
            lp += (((w >> bit & 1) ? 1.0 : -1.0) - lp) * (2 * M_PI * 300 / kFs);
            d[i] += ctcssDev * lp;
        }
    }
    return d;
}
// random symbols of no known protocol: 2FSK or 4FSK (levels +-dev, +-dev/3), raised cosine with
// roll-off alpha
static std::vector<double> fskDev(double seconds, int baud, int levels, double dev, double alpha) {
    const size_t ns = (size_t)(seconds * baud);
    const double sps = kFs / baud;
    std::vector<double> d((size_t)((double)ns * sps), 0.0);
    for (size_t s = 0; s < ns; s++) {
        const int sym = (int)(rng() % (unsigned)levels);
        const double lv = levels == 2 ? (sym ? 1 : -1) : (sym * 2 - 3) / 3.0;
        const double c = ((double)s + 0.5) * sps;
        for (long i = (long)(c - 6 * sps); i <= (long)(c + 6 * sps); i++) {
            if (i < 0 || i >= (long)d.size()) continue;
            const double t = ((double)i - c) / sps, den = 1 - 4 * alpha * alpha * t * t;
            const double sinc = std::fabs(t) < 1e-9 ? 1 : sin(M_PI * t) / (M_PI * t);
            d[(size_t)i] += lv * dev * (std::fabs(den) < 1e-6 ? M_PI / 4 * sinc : sinc * cos(M_PI * alpha * t) / den);
        }
    }
    return d;
}
// NRZ symbols through a Gaussian filter (bt): POCSAG-, FLEX- and GMSK-like data
static std::vector<double> gaussDev(double seconds, int baud, int levels, double dev, double bt) {
    const size_t ns = (size_t)(seconds * baud);
    const double sps = kFs / baud;
    std::vector<double> nrz((size_t)((double)ns * sps));
    for (size_t s = 0; s < ns; s++) {
        const int sym = (int)(rng() % (unsigned)levels);
        const double lv = levels == 2 ? (sym ? 1 : -1) : (sym * 2 - 3) / 3.0;
        for (size_t i = (size_t)((double)s * sps); i < (size_t)((double)(s + 1) * sps) && i < nrz.size(); i++) nrz[i] = lv * dev;
    }
    const double sigma = sqrt(log(2.0)) / (2 * M_PI * bt) * sps;
    const int half = (int)(3 * sigma) + 1;
    std::vector<double> g(2 * (size_t)half + 1);
    double gs = 0;
    for (int k = -half; k <= half; k++) gs += g[(size_t)(k + half)] = exp(-0.5 * k * k / (sigma * sigma));
    std::vector<double> d(nrz.size());
    for (size_t i = 0; i < d.size(); i++) {
        double a = 0;
        for (int k = -half; k <= half; k++) {
            const long j = (long)i + k;
            if (j >= 0 && j < (long)d.size()) a += g[(size_t)(k + half)] * nrz[(size_t)j];
        }
        d[i] = a / gs;
    }
    return d;
}
// Bell 202 AFSK 1200 Bd (1200/2200 Hz) as audio on FM; with period: packets of len s every period s
static std::vector<double> afskDev(double seconds, double dev, double len = 0, double period = 0) {
    const size_t n = (size_t)(seconds * kFs);
    std::vector<double> d(n);
    double ph = 0, bitPh = 0;
    int bit = 0;
    for (size_t i = 0; i < n; i++) {
        bitPh += 1200.0 / kFs;
        if (bitPh >= 1) { bitPh -= 1; bit = (int)(rng() & 1); }
        ph += 2 * M_PI * (bit ? 2200 : 1200) / kFs;
        const bool on = period <= 0 || fmod((double)i / kFs, period) < len;
        d[i] = on ? dev * sin(ph) : 0;
    }
    return d;
}
// data in bursts on a carrier that stays: 30 ms of 4FSK every 60 ms, unmodulated in between
static std::vector<double> burstDev(double seconds) {
    std::vector<double> d = fskDev(seconds, 4800, 4, 1944, 0.2);
    const size_t frame = (size_t)(0.06 * kFs);
    for (size_t i = 0; i < d.size(); i++) if (i % frame >= frame / 2) d[i] = 0;
    return d;
}
static std::vector<uint8_t> noiseIq(double seconds, float noise) {
    std::normal_distribution<float> nd(0, noise);
    std::vector<uint8_t> cu8((size_t)(2 * kFs * seconds));
    for (auto& v : cu8) v = (uint8_t)std::clamp((int)lrint(127.4 + 100 * nd(rng)), 0, 255);
    return cu8;
}
// noise only where the carrier is off: the FM signal with a carrier of 0 there
static std::vector<uint8_t> burstsIq(const std::vector<std::vector<double>>& parts, double gap, float noise) {
    std::vector<uint8_t> out;
    for (auto& p : parts) {
        auto a = fmIq(p, 0, noise, rng);
        out.insert(out.end(), a.begin(), a.end());
        auto g = noiseIq(gap, noise);
        out.insert(out.end(), g.begin(), g.end());
    }
    return out;
}
static std::vector<uint8_t> tmoIq(double seconds, float noise) {
    tetratx::Sym s;
    tetratx::tmoCarrier(s, (int)(seconds * 18000 / 255), rng);
    return tetratx::iq(s, kFs, kOff, 0, 0.35, noise, rng);
}
static std::vector<uint8_t> dmoIq(int multiframes, float noise) {
    tetratx::Sym s;
    tetratx::dmoCall(s, multiframes, rng);
    for (int i = 0; i < 18000; i++) s.push_back(0);  // a second without carrier after it
    return tetratx::iq(s, kFs, kOff, 300, 0.35, noise, rng);
}

static std::string names(const std::set<int>& s, const char* const* n) {
    std::string r;
    for (int k : s) r += (r.empty() ? "" : ", ") + std::string(n[k]);
    return r.empty() ? "-" : r;
}

struct Sig { std::string name; std::vector<uint8_t> iq; int kind; int system; };

static std::vector<Sig> voiceSignals(const std::vector<std::string>& dmrFiles, float noise) {
    std::vector<Sig> sigs;
    for (auto& f : dmrFiles) {
        auto d = netid::dmrDev(f);
        if (!d.empty()) sigs.push_back({"DMR (" + f.substr(f.find_last_of('/') + 1) + ")", fmIq(d, 0, noise, rng), VoiceAuto::Dmr, -1});
    }
    sigs.push_back({"dPMR", fmIq(dpmrDeviation(40, rng), 0, noise, rng), VoiceAuto::Dpmr, -1});
    sigs.push_back({"NXDN48", fmIq(nxdnDev(false), 0, noise, rng), VoiceAuto::Nxdn48, -1});
    sigs.push_back({"NXDN96", fmIq(nxdnDev(true), 0, noise, rng), VoiceAuto::Nxdn96, -1});
    sigs.push_back({"D-STAR", fmIq(netid::dstarDev(rng), 0, noise, rng), VoiceAuto::Dstar, -1});
    sigs.push_back({"YSF", fmIq(netid::ysfDev(rng), 0, noise, rng), VoiceAuto::Ysf, -1});
    sigs.push_back({"M17", fmIq(netid::m17Dev(rng), 0, noise, rng), VoiceAuto::M17, -1});
    std::mt19937 own(12);  // its own generator: the random signals of the tests behind stay what they were
    sigs.push_back({"P25", fmIq(p25VoiceDev(), 0, noise, own), VoiceAuto::P25Voice, -1});
    sigs.push_back({"P25 Phase 2", p25Phase2Iq(noise, own), VoiceAuto::P25Voice, -1});
    return sigs;
}

static void eachModeAlone(const std::vector<std::string>& dmrFiles) {
    printf("Jede Betriebsart allein (Auto, 240 kS/s), Kreuzmatrix: Blöcke, in denen eine Betriebsart gewonnen hat\n");
    printf("   %-26s", "Signal");
    for (auto n : kKind) printf("%8s", n);
    printf("   erkannt nach\n");
    for (auto& s : voiceSignals(dmrFiles, 0.02f)) {
        Heard h = listen(s.iq);
        int count[VoiceAuto::kKinds] = {};
        for (int k : h.kinds) if (k >= 0) count[k]++;
        printf("   %-26s", s.name.c_str());
        for (int k = 0; k < VoiceAuto::kKinds; k++) printf("%8d", count[k]);
        printf("   %.2f s\n", h.firstAt);
        CHECK(h.kindSet == std::set<int>{s.kind} && h.sysSet.empty(), "%s: nur %s erkannt (%s)", s.name.c_str(), kKind[s.kind], names(h.kindSet, kKind).c_str());
        const double limit = s.kind == VoiceAuto::Dstar ? 1.5 : 1.0;  // D-STAR: three checks
        CHECK(h.firstAt >= 0 && h.firstAt < limit, "%s: in %.2f s erkannt", s.name.c_str(), h.firstAt);
        CHECK(h.events[s.kind] > 0, "%s: sein Decoder meldet das Gespräch (%zu Ereignisse)", s.name.c_str(), h.events[s.kind]);
        size_t others = 0;
        for (int k = 0; k < VoiceAuto::kKinds; k++) if (k != s.kind) others += h.events[k];
        CHECK(others == 0, "%s: kein anderer Decoder meldet etwas (%zu)", s.name.c_str(), others);
        CHECK(fmBlocks(h) == 0, "%s: nie als analoges FM gespielt (%d Blöcke)", s.name.c_str(), fmBlocks(h));
    }
}

// D-STAR's, YSF's and P25's speech as jni.cpp hands it on (dstarSpeech, ysfSpeech, p25Speech): the frames their
// decoders give, through VoiceAuto::speaks
static void dvSpeech(const std::vector<std::string>& dmrFiles) {
    printf("Sprache von D-STAR, YSF und P25 (Auto): Rahmen gespielt / zurückgehalten\n");
    struct Count { int played = 0, held = 0, firsts = 0, wrong = 0; bool firstPlayedFirst = false; };
    for (auto& s : voiceSignals(dmrFiles, 0.02f)) {
        Count c[3];  // 0 D-STAR, 1 YSF, 2 P25
        auto take = [&](VoiceAuto& va, int i, int kind, bool first) {
            if (!va.speaks(kind, first)) { c[i].held++; return; }
            if (c[i].played == 0) c[i].firstPlayedFirst = first;
            c[i].played++;
            if (first) c[i].firsts++;
            if (va.state().kind != kind) c[i].wrong++;  // played while another mode won or none
        };
        listen(s.iq, kAuto, true, [&](DstarDecoder& ds, YsfDecoder& ys, P25VoiceDecoder& p25v, P25Phase2Decoder& p25p2, VoiceAuto& va) {
            ds.setVoiceSink([&](const char[4][24], bool first) { take(va, 0, VoiceAuto::Dstar, first); });
            ys.setVoiceSink([&](const YsfDecoder::Voice& v) { take(va, 1, VoiceAuto::Ysf, v.first); });
            p25v.setVoiceSink([&](const char[8][23], bool first) { take(va, 2, VoiceAuto::P25Voice, first); });
            p25p2.setVoiceSink([&](int, const char[4][24], bool first) { take(va, 2, VoiceAuto::P25Voice, first); });
        });
        printf("   %-26s D-STAR %d / %d, YSF %d / %d, P25 %d / %d\n", s.name.c_str(), c[0].played, c[0].held, c[1].played, c[1].held, c[2].played, c[2].held);
        for (int i = 0; i < 3; i++) {
            const int kind = i == 0 ? VoiceAuto::Dstar : i == 1 ? VoiceAuto::Ysf : VoiceAuto::P25Voice;
            const char* n = kKind[kind];
            CHECK(c[i].wrong == 0, "%s: %s spricht nur, solange Auto %s gewählt hat (%d Rahmen sonst)", s.name.c_str(), n, n, c[i].wrong);
            if (s.kind == kind) {
                CHECK(c[i].played > 0, "%s: die Sprache wird gespielt, sobald Auto die Betriebsart gewählt hat (%d Rahmen)", s.name.c_str(), c[i].played);
                CHECK(c[i].firstPlayedFirst && c[i].firsts == 1, "%s: die Sprachausgabe beginnt mit dem ersten gespielten Rahmen neu (%d Neuanfänge)", s.name.c_str(), c[i].firsts);
            } else {
                CHECK(c[i].played == 0, "%s: %s bleibt stumm (%d Rahmen)", s.name.c_str(), n, c[i].played);
            }
        }
        if (s.kind == VoiceAuto::Dstar)
            CHECK(c[0].held > 0, "D-STAR: Rahmen, bevor Auto D-STAR gewählt hat, bleiben stumm (%d zurückgehalten)", c[0].held);
    }
}

static void nothing() {
    printf("Kein Digitalfunk:\n");
    struct N { std::string name; std::vector<uint8_t> iq; };
    std::vector<N> sigs;
    sigs.push_back({"Rauschen 20 s", noiseIq(20, 0.3f)});
    sigs.push_back({"Rauschen schwach 10 s", noiseIq(10, 0.05f)});
    sigs.push_back({"Analoges FM 10 s", fmIq(analogDev(10), 0, 0.02f, rng)});
    sigs.push_back({"Analoges FM verrauscht 10 s", fmIq(analogDev(10), 0, 0.2f, rng)});
    sigs.push_back({"Träger ohne Modulation 5 s", fmIq(silence(5), 0, 0.02f, rng)});
    {
        // 4800 bit/s GMSK of random bits with two D-STAR data syncs in their 420 ms rhythm and
        // nothing else of D-STAR: what some other data signals look like to the D-STAR decoder
        DstarTx tx;
        static const uint8_t sync[3] = {0x55, 0x2D, 0x16};
        auto noise = [&](int n) { for (int i = 0; i < n; i++) tx.bits.push_back((uint8_t)(rng() & 1)); };
        noise(2400);
        tx.frame(sync);
        noise(21 * 96 - 96);
        tx.frame(sync);
        noise(4800);
        sigs.push_back({"GMSK mit zwei D-STAR-Datensyncs", fmIq(gmsk(tx.bits, kFs), 0, 0.02f, rng)});
    }
    for (auto& s : sigs) {
        Heard h = listen(s.iq);
        CHECK(h.kindSet.empty() && h.sysSet.empty(), "%s: nichts erkannt (%s / %s)", s.name.c_str(), names(h.kindSet, kKind).c_str(), names(h.sysSet, kSys).c_str());
    }
}

static void networks() {
    printf("Erkannt, nicht dekodiert (Auto):\n");
    std::vector<Sig> sigs;
    sigs.push_back({"TETRA (Basisstation)", tmoIq(4, 0.02f), -1, VoiceAuto::Tetra});
    sigs.push_back({"TETRA verrauscht", tmoIq(4, 0.08f), -1, VoiceAuto::Tetra});
    sigs.push_back({"TETRA DMO", dmoIq(3, 0.02f), -1, VoiceAuto::TetraDmo});
    sigs.push_back({"TETRA DMO verrauscht", dmoIq(3, 0.1f), -1, VoiceAuto::TetraDmo});
    sigs.push_back({"Tetrapol", fmIq(tetrapolDev(), 0, 0.03f, rng), -1, VoiceAuto::Tetrapol});
    sigs.push_back({"P25", fmIq(p25Dev(), 0, 0.03f, rng), -1, VoiceAuto::P25});
    for (auto& s : sigs) {
        Heard h = listen(s.iq);
        float k = 0, sh = 0;
        int n = 0;
        for (size_t i = h.kappa.size() / 4; i < h.kappa.size(); i++) { k += h.kappa[i]; sh += h.share[i]; n++; }
        printf("   %-22s Hüllkurve E|z|^4/(E|z|^2)^2 %.2f, Anteil im Kanal %.2f, erkannt nach %.2f s, DMO %.1f Bursts/s\n", s.name.c_str(), k / n, sh / n, h.firstAt, h.dmoRate);
        CHECK(h.sysSet == std::set<int>{s.system}, "%s: als %s erkannt (%s)", s.name.c_str(), kSys[s.system], names(h.sysSet, kSys).c_str());
        CHECK(h.kindSet.empty(), "%s: keine Sprech-Betriebsart (%s)", s.name.c_str(), names(h.kindSet, kKind).c_str());
        CHECK(h.peak == 0, "%s: stumm (Spitze %.4f)", s.name.c_str(), h.peak);
        CHECK(fmBlocks(h) == 0, "%s: nie als analoges FM gespielt (%d Blöcke)", s.name.c_str(), fmBlocks(h));
    }
    // the trunked decoder recognising only (as Auto runs it): it decodes no block, not the BSCH of a
    // main carrier and not the SCH/S (DMAC-SYNC) of a Direct Mode synchronization burst
    for (int dmo = 0; dmo < 2; dmo++) {
        auto iq = dmo ? dmoIq(3, 0.02f) : tmoIq(3, 0.02f);
        AudioOut ao;
        AnalogRx rx(ao);
        TetraDecoder te;
        te.setRecogniseOnly(true);
        rx.setInputRate(AnalogRx::kNarrowRate);
        rx.setOffset(kOff);
        rx.setDemod(Demod::AM, 25000);
        rx.setSquelch(-200.f);
        rx.setIqSink([&](const cf* p, size_t n) { te.feed(p, n); });
        for (size_t i = 0; i < iq.size(); i += 16384) rx.onSamples(iq.data() + i, std::min<size_t>(16384, iq.size() - i));
        const auto st = te.stats();
        CHECK(!te.cell().valid && st.syncs == 0 && st.bschBlocks == 0 && st.bnchBlocks == 0 && st.sysinfos == 0,
              "%s: nur erkannt, kein Block dekodiert (gesperrt %d, Bursts %ld von %ld Zeitschlitzen)", dmo ? "TETRA DMO" : "TETRA-Basisstation", st.locked, st.bursts, st.burstSlots);
    }
    // Direct Mode bursts: counted in a clean signal (setup 4 + 1 synchronization bursts per
    // multiframe, 16 normal bursts per multiframe, three multiframes)
    {
        tetratx::Sym s;
        tetratx::dmoCall(s, 3, rng);
        auto iq = tetratx::iq(s, 48000, 0, 0, 0.35, 0.01f, rng);
        std::vector<cf> x(iq.size() / 2);
        for (size_t i = 0; i < x.size(); i++) x[i] = cf((iq[2 * i] - 127.4f) / 100.f, (iq[2 * i + 1] - 127.4f) / 100.f);
        TetraDmoDetector det;
        det.feed(x.data(), x.size());
        const auto& st = det.stats();
        CHECK(st.dsbs == 4 + 2 * 3 && st.dnbs == 15 + 17 * 2, "DMO-Bursts gezählt: %lld Synchronisation (soll 10), %lld normal (soll 49)", st.dsbs, st.dnbs);
        // the same on a trunked main carrier: its synchronization bursts lack the P3 preamble
        tetratx::Sym t;
        tetratx::tmoCarrier(t, 18 * 4 * 8, rng);
        auto iq2 = tetratx::iq(t, 48000, 0, 0, 0.35, 0.01f, rng);
        std::vector<cf> y(iq2.size() / 2);
        for (size_t i = 0; i < y.size(); i++) y[i] = cf((iq2[2 * i] - 127.4f) / 100.f, (iq2[2 * i + 1] - 127.4f) / 100.f);
        TetraDmoDetector det2;
        det2.feed(y.data(), y.size());
        CHECK(det2.stats().dsbs == 0 && det2.stats().dnbs == 0, "Basisstation: keine DMO-Bursts (%lld, %lld)", det2.stats().dsbs, det2.stats().dnbs);
    }
    {
        // the voice signals give no system either
        size_t wrong = 0;
        for (auto& s : voiceSignals({}, 0.02f)) wrong += listen(s.iq).sysSet.size();
        CHECK(wrong == 0, "Sprech-Betriebsarten: kein TETRA, Tetrapol oder P25 (%zu)", wrong);
    }
    // pre-check of noise: below the share TETRA needs
    {
        Heard h = listen(noiseIq(3, 0.3f));
        float sh = 0;
        for (float v : h.share) sh += v;
        sh /= (float)h.share.size();
        printf("   Rauschen: Anteil im Kanal %.2f (Schwelle %.2f)\n", sh, VoiceAuto::kNoiseShare);
        CHECK(sh < VoiceAuto::kNoiseShare - 0.03f, "Rauschen liegt unter der Schwelle der Vorprüfung");
    }
}

static void sequence(const std::vector<std::string>& dmrFiles) {
    printf("Folge verschiedener Betriebsarten auf einem Kanal (je 2 s Pause):\n");
    std::vector<std::vector<double>> parts;
    std::vector<int> want;
    if (!dmrFiles.empty()) { parts.push_back(netid::dmrDev(dmrFiles[0])); want.push_back(VoiceAuto::Dmr); }
    parts.push_back(netid::m17Dev(rng)); want.push_back(VoiceAuto::M17);
    parts.push_back(nxdnDev(true)); want.push_back(VoiceAuto::Nxdn96);
    parts.push_back(dpmrDeviation(30, rng)); want.push_back(VoiceAuto::Dpmr);
    parts.push_back(netid::ysfDev(rng)); want.push_back(VoiceAuto::Ysf);
    parts.push_back(netid::dstarDev(rng)); want.push_back(VoiceAuto::Dstar);
    parts.push_back(nxdnDev(false)); want.push_back(VoiceAuto::Nxdn48);
    if (!dmrFiles.empty()) { parts.push_back(netid::dmrDev(dmrFiles[0])); want.push_back(VoiceAuto::Dmr); }
    parts.push_back(netid::m17Dev(rng)); want.push_back(VoiceAuto::M17);
    Heard h = listen(burstsIq(parts, 2.0, 0.02f));
    std::vector<int> got;
    for (int k : h.kinds) if (k >= 0 && (got.empty() || got.back() != k)) got.push_back(k);
    std::string a, b;
    for (int k : want) a += std::string(a.empty() ? "" : " ") + kKind[k];
    for (int k : got) b += std::string(b.empty() ? "" : " ") + kKind[k];
    printf("   gesendet: %s\n   erkannt:  %s\n", a.c_str(), b.c_str());
    CHECK(got == want, "jede Sendung erkannt, in ihrer Reihenfolge");
    // back to detecting between them
    int gaps = 0;
    for (size_t i = 1; i < h.kinds.size(); i++) gaps += h.kinds[i] < 0 && h.kinds[i - 1] >= 0;
    CHECK(gaps >= (int)want.size() - 1, "zwischen den Sendungen wieder auf Suche (%d mal)", gaps);
    // and right after one another, without a pause: the next mode takes over
    std::vector<std::vector<double>> joined = {netid::m17Dev(rng), netid::ysfDev(rng), nxdnDev(true)};
    Heard j = listen(burstsIq(joined, 0.0, 0.02f));
    std::vector<int> g2;
    for (int k : j.kinds) if (k >= 0 && (g2.empty() || g2.back() != k)) g2.push_back(k);
    CHECK((g2 == std::vector<int>{VoiceAuto::M17, VoiceAuto::Ysf, VoiceAuto::Nxdn96}), "ohne Pause: M17, YSF, NXDN96 nacheinander (%zu Wechsel)", g2.size());
}

// The FM fallback of Auto (VoiceAuto::kFm): only a channel with analogue FM alone plays as FM
static void fmFallback(const std::vector<std::string>& dmrFiles) {
    printf("Analoges FM in Auto (Rückfall auf FM):\n");
    printf("   Pegelschwankung (80./20. Perzentil des mittleren Betrags in 10 ms, quadriert; Schwelle %.1f) und kleinste Kurtosis je Symbolphase (Schwelle %.1f), höchste Werte:\n",
           VoiceAuto::kFmDepth, VoiceAuto::kFmKurtosis);
    struct S { std::string name; std::vector<uint8_t> iq; };
    std::vector<S> speech;
    speech.push_back({"FM-Sprache 10 s", fmIq(speechDev(10, 3000), 0, 0.02f, rng)});
    speech.push_back({"FM-Sprache verrauscht 10 s", fmIq(speechDev(10, 3000), 0, 0.3f, rng)});
    speech.push_back({"FM-Sprache stark verrauscht 10 s", fmIq(speechDev(10, 3000), 0, 0.5f, rng)});
    speech.push_back({"FM-Sprache 1,5 kHz Hub 10 s", fmIq(speechDev(10, 1500), 0, 0.02f, rng)});
    speech.push_back({"FM-Sprache mit CTCSS 88,5 Hz", fmIq(speechDev(10, 2500, 88.5, 500), 0, 0.02f, rng)});
    speech.push_back({"1,5 kHz Hub, CTCSS 67 Hz", fmIq(speechDev(10, 1500, 67.0, 500), 0, 0.02f, rng)});
    speech.push_back({"2 kHz Hub, CTCSS 250,3 Hz", fmIq(speechDev(10, 2000, 250.3, 600), 0, 0.02f, rng)});
    speech.push_back({"1,5 kHz Hub, DCS 023 verrauscht", fmIq(speechDev(10, 1500, 0, 600, 23), 0, 0.3f, rng)});
    speech.push_back({"2 kHz Hub, DCS 023", fmIq(speechDev(10, 2000, 0, 600, 23), 0, 0.02f, rng)});
    float depthMin = 1e9f;
    std::vector<float> speechKurts;
    for (auto& s : speech) {
        Heard h = listen(s.iq);
        printf("   %-30s FM nach %.2f s, %d von %zu Blöcken, Spitze %.3f, Pegelschwankung bis %.1f, Kurtosis Median %.2f\n", s.name.c_str(), h.fmAt, fmBlocks(h),
               h.fm.size(), h.fmPeak, h.depthMax, percentile(h.kurts, 0.5f));
        CHECK(h.fmAt > 1.0 && h.fmAt < 4.0, "%s: als FM gespielt nach %.2f s (nicht vor 1 s: so lange sucht Auto Digitalfunk)", s.name.c_str(), h.fmAt);
        CHECK(h.kindSet.empty() && h.sysSet.empty(), "%s: keine digitale Betriebsart (%s / %s)", s.name.c_str(), names(h.kindSet, kKind).c_str(), names(h.sysSet, kSys).c_str());
        CHECK(h.fmPeak > 0.05f && h.otherPeak == 0, "%s: der FM-Ton ist zu hören (Spitze %.3f), vorher stumm (%.4f)", s.name.c_str(), h.fmPeak, h.otherPeak);
        // once FM plays it stays to the end of the transmission (the speech pauses included)
        size_t first = 0;
        while (first < h.fm.size() && !h.fm[first]) first++;
        CHECK(std::count(h.fm.begin() + (long)first, h.fm.end(), false) == 0, "%s: FM bis zum Ende der Sendung", s.name.c_str());
        depthMin = std::min(depthMin, h.depthMax);
        speechKurts.insert(speechKurts.end(), h.kurts.begin(), h.kurts.end());
    }
    {
        Heard h = listen(speech[4].iq);
        CHECK(h.ctcss >= 0 && ToneSquelch::kTones[h.ctcss] == 88.5f, "FM mit CTCSS: der Ton wird erkannt (%.1f Hz)", h.ctcss >= 0 ? ToneSquelch::kTones[h.ctcss] : 0.f);
        Heard c = listen(speech[8].iq);
        CHECK(c.dcs != 0, "FM mit DCS: der Code wird erkannt (%d)", c.dcs);
    }
    // the time from block b on until FM plays again (-1: never)
    auto backAfter = [](const Heard& h, size_t b) {
        for (size_t i = b; i < h.fm.size(); i++) if (h.fm[i]) return (double)(i - b + 1) * 8192 / kFs;
        return -1.0;
    };
    const auto block = [](double t) { return (size_t)(t * kFs * 2 / 16384); };
    // a short fade (60 and 120 ms, the carrier gone): FM stops with it and comes back once the
    // speech after it passes the check (the measurements before it are kept)
    double backMax = 0;
    for (double fade : {0.06, 0.12}) {
        for (int r = 0; r < 4; r++) {
            auto iq = fmIq(speechDev(10, 3000), 0, 0.3f, rng);
            auto gap = noiseIq(fade, 0.3f);
            std::copy(gap.begin(), gap.end(), iq.begin() + (long)(2 * (size_t)(5 * kFs)));
            Heard h = listen(iq);
            const double back = backAfter(h, block(5 + fade) + 1);
            backMax = back < 0 ? 99 : std::max(backMax, back);
            CHECK(h.fmAt > 0 && back >= 0 && back < 1.0, "Schwund von %.0f ms nach 5 s (Lauf %d): FM wieder nach %.2f s", fade * 1000, r + 1, back);
        }
    }
    printf("   nach einem kurzen Schwund wieder FM nach höchstens %.2f s\n", backMax);
    // the end of a call: the carrier gone, no receiver noise plays as FM
    for (float noise : {0.02f, 0.3f}) {
        auto iq = fmIq(speechDev(5, 3000), 0, noise, rng);
        auto off = noiseIq(1.0, 0.3f);
        iq.insert(iq.end(), off.begin(), off.end());
        Heard h = listen(iq);
        size_t loud = 0;
        float speechPeak = 0, endPeak = 0;
        for (size_t i = block(4.0); i < block(5.0) && i < h.blockPeak.size(); i++) speechPeak = std::max(speechPeak, h.blockPeak[i]);
        for (size_t i = block(5.0) + 1; i < h.blockPeak.size(); i++) endPeak = std::max(endPeak, h.blockPeak[i]);
        for (size_t i = block(5.0) + 2; i < h.blockPeak.size(); i++) loud += h.blockPeak[i] > 0;
        CHECK(h.fmAt > 0 && loud == 0 && endPeak <= speechPeak, "Ende der Sendung (Rauschen %.2f): danach kein Rauschen als FM (Spitze %.3f, Sprache davor %.3f; %zu Blöcke mit Ton ab dem zweiten)",
              noise, endPeak, speechPeak, loud);
    }
    // FM, a short gap, then data of no known protocol: the data never plays as FM
    for (double gap : {0.05, 0.1, 0.15, 0.3}) {
        for (int k = 0; k < 2; k++) {
            auto iq = fmIq(speechDev(5, 3000), 0, 0.02f, rng);
            auto g = noiseIq(gap, 0.3f);
            iq.insert(iq.end(), g.begin(), g.end());
            auto d = k == 0 ? fmIq(fskDev(4, 4800, 4, 1944, 0.2), 0, 0.02f, rng) : fmIq(fskDev(4, 1200, 2, 3000, 0.5), 0, 0.02f, rng);
            iq.insert(iq.end(), d.begin(), d.end());
            Heard h = listen(iq);
            CHECK(h.fmAt > 0 && h.fmBlocksAfter(block(5.0) + 1) == 0, "FM, %.0f ms Lücke, dann %s: die Daten nie als FM (%d Blöcke)", gap * 1000,
                  k == 0 ? "4FSK 4800 Bd" : "2FSK 1200 Bd", h.fmBlocksAfter(block(5.0) + 1));
        }
    }
    // the filter set again while FM plays (the signal detector starts afresh): FM comes back
    {
        auto iq = fmIq(speechDev(10, 3000), 0, 0.02f, rng);
        const size_t at = 2 * (size_t)(5 * kFs);
        bool off = false, after = false;
        Heard h = listen(iq, kAuto, true, nullptr, [&](AnalogRx& rx, VoiceAuto& va, size_t i) {
            if (i <= at && at < i + 16384) {
                after = va.fm();
                rx.setDemod(Demod::NFM, 12500);  // the filter set again, as a filter change in the app
            }
        });
        const double back = backAfter(h, at / 16384 + 1);
        CHECK(after && back >= 0 && back < 0.6, "Filter neu gesetzt, während FM spielt: FM wieder nach %.2f s", back);
        Heard r = listen(iq, kAuto, true, nullptr, [&](AnalogRx& rx, VoiceAuto& va, size_t i) {
            if (i <= at && at < i + 16384) {
                off = va.fm();
                va.retuned(446'006'250);  // another channel
                rx.voiceRetuned(446'006'250);
                off = off && !va.fm();
            }
        });
        // the first block after the retune: its output is not FM (fm() read before the block)
        size_t blk = at / 16384 + 1;
        CHECK(off && blk < r.fm.size() && !r.fm[blk], "Umstimmen auf einen anderen Kanal: FM endet sofort, der nächste Block ist kein FM");
        CHECK(r.fmBlocksAfter(blk) > 0, "auf dem neuen Kanal (dasselbe Signal) wieder FM nach der Erkennung");
    }
    // a system recognised in the transmission before (still shown 3 s, TETRA DMO 10 s) does not keep
    // the next analogue call from playing as FM
    {
        struct Before { std::string name; std::vector<uint8_t> iq; int system; };
        std::vector<Before> before;
        before.push_back({"P25", fmIq(p25Dev(), 0, 0.03f, rng), VoiceAuto::P25});
        before.push_back({"Tetrapol", fmIq(tetrapolDev(), 0, 0.03f, rng), VoiceAuto::Tetrapol});
        before.push_back({"TETRA DMO", dmoIq(3, 0.02f), VoiceAuto::TetraDmo});
        for (auto& b : before) {
            std::vector<uint8_t> iq = b.iq;
            auto gap = noiseIq(b.system == VoiceAuto::TetraDmo ? 2.0 : 1.0, 0.3f);
            iq.insert(iq.end(), gap.begin(), gap.end());
            auto fm = fmIq(speechDev(6, 3000), 0, 0.02f, rng);
            iq.insert(iq.end(), fm.begin(), fm.end());
            Heard h = listen(iq);
            bool both = false;
            for (size_t i = 0; i < h.fm.size(); i++) both = both || (h.fm[i] && h.systems[i] >= 0);
            size_t first = 0;
            while (first < h.fm.size() && !h.fm[first]) first++;
            const long cut = std::count(h.fm.begin() + (long)first, h.fm.end(), false);
            CHECK(h.sysSet.count(b.system) && fmBlocks(h) > 0 && !both && cut == 0, "%s, dann gleich ein analoger Ruf: erst %s, dann FM (%d Blöcke) ohne Unterbrechung (%ld), nie beides zugleich",
                  b.name.c_str(), kSys[b.system], fmBlocks(h), cut);
        }
    }
    // data of no known protocol, continuous or in bursts: never FM
    std::vector<S> data;
    for (float noise : {0.02f, 0.3f, 0.5f}) {
        char n[32];
        snprintf(n, sizeof n, ", Rauschen %.2f", noise);
        data.push_back({std::string("4FSK 4800 Bd") + n, fmIq(fskDev(6, 4800, 4, 1944, 0.2), 0, noise, rng)});
        data.push_back({std::string("4FSK 2400 Bd") + n, fmIq(fskDev(6, 2400, 4, 1050, 0.2), 0, noise, rng)});
        data.push_back({std::string("2FSK 600 Bd") + n, fmIq(fskDev(6, 600, 2, 3000, 0.5), 0, noise, rng)});
        data.push_back({std::string("2FSK 1200 Bd") + n, fmIq(fskDev(6, 1200, 2, 3000, 0.5), 0, noise, rng)});
        data.push_back({std::string("2FSK 2400 Bd") + n, fmIq(fskDev(6, 2400, 2, 2400, 0.5), 0, noise, rng)});
        data.push_back({std::string("2FSK 4800 Bd") + n, fmIq(fskDev(6, 4800, 2, 2400, 0.5), 0, noise, rng)});
        data.push_back({std::string("2FSK 9600 Bd") + n, fmIq(fskDev(6, 9600, 2, 3000, 0.5), 0, noise, rng)});
        data.push_back({std::string("4FSK-Bursts auf Träger") + n, fmIq(burstDev(6), 0, noise, rng)});
    }
    // a weak carrier without modulation: its noise does not move the level as speech does
    for (float noise : {0.6f, 0.75f, 0.9f}) {
        char n[64];
        snprintf(n, sizeof n, "Träger schwach, Rauschen %.2f", noise);
        Heard h = listen(fmIq(silence(8), 0, noise, rng));
        printf("   %-36s Pegelschwankung bis %.2f\n", n, h.depthMax);
        CHECK(fmBlocks(h) == 0 && h.peak == 0, "%s: nie als FM gespielt, stumm (%d Blöcke)", n, fmBlocks(h));
    }
    // continuous data from 2400 Bd up: the level does not move (depth under the threshold); slow
    // 2FSK and data in bursts move it, and cluster at their symbol rate (kurtosis under its threshold)
    float depthMax = 0;
    std::vector<float> clusterKurts;
    for (auto& s : data) {
        Heard h = listen(s.iq);
        const bool moves = s.name.find("Bursts") != std::string::npos || s.name.find(" 600 ") != std::string::npos || s.name.find(" 1200 ") != std::string::npos;
        if (moves) printf("   %-36s Pegelschwankung bis %.1f, Kurtosis Median %.2f, 90. Perzentil %.2f\n", s.name.c_str(), h.depthMax, percentile(h.kurts, 0.5f), percentile(h.kurts, 0.9f));
        else printf("   %-36s Pegelschwankung bis %.2f\n", s.name.c_str(), h.depthMax);
        CHECK(fmBlocks(h) == 0 && h.peak == 0, "%s: nie als FM gespielt, stumm (%d Blöcke, Spitze %.4f)", s.name.c_str(), fmBlocks(h), h.peak);
        if (moves) clusterKurts.insert(clusterKurts.end(), h.kurts.begin(), h.kurts.end());
        else depthMax = std::max(depthMax, h.depthMax);
    }
    printf("   Abstand Pegelschwankung (Schwelle %.1f): Daten ab 2400 Bd höchstens %.2f, FM-Sprache bis mindestens %.2f\n", VoiceAuto::kFmDepth, depthMax, depthMin);
    printf("   Abstand Kurtosis (Schwelle %.1f): langsames 2FSK und Bursts höchstens %.2f, 90. Perzentil %.2f; FM-Sprache Median %.2f, %.0f %% darüber\n", VoiceAuto::kFmKurtosis,
           percentile(clusterKurts, 1.f), percentile(clusterKurts, 0.9f), percentile(speechKurts, 0.5f), 100 * (1 - share(speechKurts, VoiceAuto::kFmKurtosis)));
    // the margins (what never plays is checked above, case by case): with room for the noise of
    // another platform's random numbers (about 20 % between data and the thresholds here)
    CHECK(depthMax < VoiceAuto::kFmDepth && depthMin > VoiceAuto::kFmDepth * 1.5f, "die Schwelle der Pegelschwankung liegt zwischen Daten ab 2400 Bd und Sprache");
    CHECK(percentile(clusterKurts, 0.9f) < VoiceAuto::kFmKurtosis * 0.9f && percentile(speechKurts, 0.5f) > VoiceAuto::kFmKurtosis,
          "die Kurtosis-Schwelle liegt über fast allem langsamen 2FSK und allen Bursts und unter der Hälfte der Sprache");
    // speech at the edge: how often it plays as FM within 4 s, over 8 runs each
    float edgeQuiet = 1e9f;
    {
        struct C { const char* name; double peak, tone, toneDev; int dcs; float noise; int need; };
        for (const C& c : {C{"1,5 kHz Hub, Rauschen 0,5", 1500, 0, 0, 0, 0.5f, 6}, C{"1 kHz Hub, Rauschen 0,3", 1000, 0, 0, 0, 0.3f, 6},
                           C{"3 kHz Hub, Rauschen 0,5", 3000, 0, 0, 0, 0.5f, 7}, C{"1,5 kHz Hub, CTCSS 250,3 Hz", 1500, 250.3, 700, 0, 0.02f, 7},
                           C{"1,5 kHz Hub, CTCSS 203,5 Hz, Rauschen 0,3", 1500, 203.5, 500, 0, 0.3f, 7}, C{"1,5 kHz Hub, DCS 023, Rauschen 0,3", 1500, 0, 750, 23, 0.3f, 7}}) {
            int hits = 0, cut = 0;
            double sum = 0;
            std::vector<float> q;
            for (int r = 0; r < 8; r++) {
                Heard h = listen(fmIq(speechDev(8, c.peak, c.tone, c.toneDev, c.dcs), 0, c.noise, rng));
                if (h.fmAt > 0 && h.fmAt < 4) { hits++; sum += h.fmAt; }
                size_t f = 0;
                while (f < h.fm.size() && !h.fm[f]) f++;
                cut += (int)std::count(h.fm.begin() + (long)f, h.fm.end(), false);
                q.push_back(percentile(h.quiets, 0.5f));
            }
            const float qLow = percentile(q, 0.f);
            edgeQuiet = std::min(edgeQuiet, qLow);
            printf("   %-44s FM in %d von 8 Läufen, im Mittel nach %.2f s, Ruhe des Trägers mindestens %.1f dB\n", c.name, hits, hits ? sum / hits : -1.0, qLow);
            CHECK(hits >= c.need && cut == 0, "%s: FM in mindestens %d von 8 Läufen (%d), danach ohne Unterbrechung (%d Blöcke)", c.name, c.need, hits, cut);
        }
    }
    // weak signals: data in bursts and a bare carrier with more noise: the carrier quiets the
    // discriminator too little for FM, over 8 runs each
    float weakQuiet = -1e9f;
    for (int kind = 0; kind < 2; kind++) {
        for (float noise : {0.7f, 0.8f, 0.9f, 1.0f, 1.1f, 1.2f}) {
            int runs = 0;
            std::vector<float> q;
            for (int r = 0; r < 8; r++) {
                Heard h = listen(fmIq(kind == 0 ? burstDev(6) : silence(6), 0, noise, rng));
                runs += fmBlocks(h) > 0 || h.peak > 0;
                q.push_back(percentile(h.quiets, 0.5f));
            }
            const float qHigh = percentile(q, 1.f);
            if (noise >= 0.8f) weakQuiet = std::max(weakQuiet, qHigh);  // 0.7: between the two, the kurtosis decides
            printf("   %-28s Rauschen %.1f: FM in %d von 8 Läufen, Ruhe des Trägers höchstens %.1f dB\n", kind == 0 ? "4FSK-Bursts auf Träger" : "Träger ohne Modulation", noise, runs, qHigh);
            CHECK(runs == 0, "%s, Rauschen %.1f: nie als FM (%d von 8 Läufen)", kind == 0 ? "4FSK-Bursts" : "Träger ohne Modulation", noise, runs);
        }
    }
    printf("   Abstand Ruhe des Trägers (Schwelle %.1f dB): Sprache am Rand mindestens %.1f dB, schwache Daten und Träger ab Rauschen 0,8 höchstens %.1f dB\n", VoiceAuto::kFmQuiet, edgeQuiet, weakQuiet);
    CHECK(weakQuiet < VoiceAuto::kFmQuiet - 1.5f, "schwache Daten und Träger liegen 1,5 dB und mehr unter der Ruhe-Schwelle");
    CHECK(edgeQuiet > VoiceAuto::kFmQuiet + 1.5f, "die Ruhe-Schwelle liegt 1,5 dB und mehr unter der Sprache am Rand");
    // more data of no known protocol, at two noise levels, two runs each: never FM
    {
        struct D { const char* name; std::function<std::vector<double>()> dev; };
        const std::vector<D> more = {
            {"4FSK 3600 Bd", [] { return fskDev(6, 3600, 4, 1500, 0.2); }},
            {"2FSK 3600 Bd", [] { return fskDev(6, 3600, 2, 2400, 0.5); }},
            {"2FSK 300 Bd", [] { return fskDev(6, 300, 2, 3000, 0.5); }},
            {"NRZ 512 Bd (POCSAG-artig)", [] { return gaussDev(6, 512, 2, 4500, 5); }},
            {"NRZ 1200 Bd (POCSAG-artig)", [] { return gaussDev(6, 1200, 2, 4500, 5); }},
            {"NRZ 2400 Bd (POCSAG-artig)", [] { return gaussDev(6, 2400, 2, 4500, 5); }},
            {"GMSK BT 0,5 4800 Bd", [] { return gaussDev(6, 4800, 2, 2400, 0.5); }},
            {"GMSK BT 0,3 9600 Bd", [] { return gaussDev(6, 9600, 2, 3000, 0.3); }},
            {"4FSK 1600 Bd (FLEX-artig)", [] { return gaussDev(6, 1600, 4, 4800, 1); }},
            {"4FSK 3200 Bd (FLEX-artig)", [] { return gaussDev(6, 3200, 4, 4800, 1); }},
            {"AFSK 1200 durchgehend", [] { return afskDev(6, 3000); }},
            {"AFSK 1200, 0,4 s je Sekunde", [] { return afskDev(6, 3000, 0.4, 1.0); }},
            {"AFSK 1200, 0,15 s je 0,5 s", [] { return afskDev(6, 3000, 0.15, 0.5); }},
        };
        for (auto& d : more) {
            int runs = 0;
            float dmax = 0, kmax = 0;
            for (float noise : {0.02f, 0.5f})
                for (int r = 0; r < 2; r++) {
                    Heard h = listen(fmIq(d.dev(), 0, noise, rng));
                    runs += fmBlocks(h) > 0 || h.peak > 0;
                    dmax = std::max(dmax, h.depthMax);
                    kmax = std::max(kmax, h.kurtMax);
                }
            printf("   %-36s Pegelschwankung bis %.2f, Kurtosis bis %.2f\n", d.name, dmax, kmax);
            CHECK(runs == 0, "%s: nie als FM (%d von 4 Läufen)", d.name, runs);
        }
    }
    // one channel: FM, then DMR, then FM again, each a transmission of its own; and DMR right after
    // FM while the carrier stays
    if (!dmrFiles.empty()) {
        const auto dmr = netid::dmrDev(dmrFiles[0]);
        for (double gap : {2.0, 0.0}) {
            Heard h = listen(burstsIq({speechDev(5, 3000), dmr, speechDev(5, 3000)}, gap, 0.02f));
            std::vector<std::string> got;
            for (size_t i = 0; i < h.kinds.size(); i++) {
                const std::string w = h.fm[i] ? "FM" : h.kinds[i] >= 0 ? kKind[h.kinds[i]] : "";
                if (!w.empty() && (got.empty() || got.back() != w)) got.push_back(w);
            }
            std::string g;
            for (auto& w : got) g += (g.empty() ? "" : " ") + w;
            bool both = false;
            for (size_t i = 0; i < h.kinds.size(); i++) both = both || (h.fm[i] && h.kinds[i] >= 0);
            if (gap > 0) CHECK((got == std::vector<std::string>{"FM", "DMR", "FM"}) && !both, "FM, DMR, FM mit Pausen: jede Sendung für sich (%s)", g.c_str());
            else CHECK(got.size() >= 2 && got[0] == "FM" && got[1] == "DMR" && !both, "DMR gleich nach FM (Träger bleibt): DMR übernimmt (%s)", g.c_str());
            if (gap == 0) {
                size_t b = (size_t)(5.0 * kFs * 2 / 16384) + 1, n = 0;
                while (b + n < h.fm.size() && h.fm[b + n]) n++;
                printf("   DMR gleich nach FM: noch %.0f ms als FM, bis DMR gewinnt\n", (double)n * 8192 / kFs * 1000);
            }
        }
        // FM, a short gap, then DMR: none of the DMR plays as FM, it is found first
        for (double gap : {0.05, 0.1, 0.15}) {
            auto iq = fmIq(speechDev(5, 3000), 0, 0.02f, rng);
            auto g = noiseIq(gap, 0.3f);
            iq.insert(iq.end(), g.begin(), g.end());
            auto d = fmIq(dmr, 0, 0.02f, rng);
            iq.insert(iq.end(), d.begin(), d.end());
            Heard h = listen(iq);
            const int after = h.fmBlocksAfter((size_t)(5.0 * kFs * 2 / 16384) + 1);
            CHECK(h.fmAt > 0 && h.kindSet.count(VoiceAuto::Dmr) && after == 0, "FM, %.0f ms Lücke, dann DMR: DMR erkannt, nichts davon als FM (%d Blöcke)", gap * 1000, after);
        }
    }
    // the manual choices never play FM: one decoder (here DMR) replaces the FM audio, a detecting
    // choice without kFm (NXDN) plays only what it found
    {
        auto iq = fmIq(speechDev(6, 3000), 0, 0.02f, rng);
        AudioOut ao;
        AnalogRx rx(ao);
        rx.setInputRate(AnalogRx::kNarrowRate);
        rx.setOffset(kOff);
        rx.setDemod(Demod::NFM, 12500);
        rx.setSquelch(-200.f);
        rx.setDmrDecoder(true);
        for (size_t i = 0; i < iq.size(); i += 16384) rx.onSamples(iq.data() + i, std::min<size_t>(16384, iq.size() - i));
        float peak = 0;
        for (float v : ao.L) peak = std::max(peak, std::fabs(v));
        CHECK(peak == 0, "Wahl DMR: FM-Sprache bleibt stumm (Spitze %.4f)", peak);
        Heard n = listen(iq, 1u << VoiceAuto::Nxdn48 | 1u << VoiceAuto::Nxdn96);
        CHECK(fmBlocks(n) == 0 && n.peak == 0, "Wahl NXDN: kein FM (%d Blöcke, Spitze %.4f)", fmBlocks(n), n.peak);
        Heard a = listen(iq, kAll | VoiceAuto::kNetworks);
        CHECK(fmBlocks(a) == 0 && a.peak == 0, "ohne kFm: kein FM (%d Blöcke)", fmBlocks(a));
    }
}

static void nxdnOnly(const std::vector<std::string>& dmrFiles) {
    printf("Nur NXDN (Wahl „NXDN“, Rate erkannt):\n");
    const unsigned mask = 1u << VoiceAuto::Nxdn48 | 1u << VoiceAuto::Nxdn96;
    Heard a = listen(fmIq(nxdnDev(false), 0, 0.02f, rng), mask);
    Heard b = listen(fmIq(nxdnDev(true), 0, 0.02f, rng), mask);
    CHECK(a.kindSet == std::set<int>{VoiceAuto::Nxdn48}, "NXDN48 erkannt (%s)", names(a.kindSet, kKind).c_str());
    CHECK(b.kindSet == std::set<int>{VoiceAuto::Nxdn96}, "NXDN96 erkannt (%s)", names(b.kindSet, kKind).c_str());
    if (!dmrFiles.empty()) {
        Heard c = listen(fmIq(netid::dmrDev(dmrFiles[0]), 0, 0.02f, rng), mask);
        CHECK(c.kindSet.empty() && c.events[VoiceAuto::Dmr] == 0, "DMR mit „NXDN“: nichts (%s)", names(c.kindSet, kKind).c_str());
    }
    Heard t = listen(tmoIq(3, 0.02f), mask);
    CHECK(t.sysSet.empty(), "ohne Auto keine Netzerkennung");
}

// detection rate (share of runs that found the mode) over the noise, with the narrow modes' own
// filter and with the plain 12.5 kHz discriminator
static void narrowFilter() {
    printf("6,25-kHz-Betriebsarten: eigenes 8-kHz-Filter gegen den 12,5-kHz-Kanal (erkannt in 5 Läufen)\n");
    printf("   Rauschen  SNR(12,5k)   dPMR eigen/12,5   NXDN48 eigen/12,5   D-STAR eigen/12,5\n");
    int gainTotal = 0, lossTotal = 0;
    for (float noise : {0.70f, 0.80f, 0.90f, 1.00f}) {
        const double snr = 10 * log10(0.25 / (2.0 * noise * noise * 12500 / kFs));
        printf("   %.2f      %5.1f dB  ", noise, snr);
        for (int k : {VoiceAuto::Dpmr, VoiceAuto::Nxdn48, VoiceAuto::Dstar}) {
            int own = 0, wide = 0;
            for (int r = 0; r < 5; r++) {
                std::vector<double> dev = k == VoiceAuto::Dpmr ? dpmrDeviation(12, rng) : k == VoiceAuto::Nxdn48 ? nxdnDev(false) : netid::dstarDev(rng);
                auto iq = fmIq(dev, 0, noise, rng);
                own += listen(iq, kAll, true).kindSet.count(k) > 0;
                wide += listen(iq, kAll, false).kindSet.count(k) > 0;
            }
            gainTotal += own > wide;
            lossTotal += own < wide;
            printf("       %d/%d          ", own, wide);
        }
        printf("\n");
    }
    CHECK(gainTotal >= lossTotal, "das eigene Filter erkennt mindestens so oft (besser %d, schlechter %d)", gainTotal, lossTotal);
}

// TETRA with speech: Direct Mode and a base station win as a voice mode and are heard, encrypted
// ones win and stay silent
static void tetraSpeech() {
    printf("TETRA mit Sprache (Auto):\n");
    using E = TetraVoice::Event;
    auto iq = [&](const tetravtx::Tx& tx, float noise) {
        tetratx::Sym s(9000, 0);
        for (auto v : tx.sym) s.push_back(std::complex<double>(v));
        s.insert(s.end(), 18000 * 5 / 2, 0);
        return tetratx::iq(s, kFs, kOff, 200, 0.35, noise, rng);
    };
    for (int enc = 0; enc < 2; enc++) {
        tetravtx::Tx tx;
        tetravtx::Dm d;
        std::mt19937 key(3);
        if (enc) d.enc = 2;
        tetravtx::dmCall(tx, d, 4, enc ? &key : nullptr);
        Heard h = listen(iq(tx, 0.05f));
        const char* n = enc ? "Direktmodus verschlüsselt" : "Direktmodus";
        CHECK(h.kindSet == std::set<int>{VoiceAuto::TetraTalk}, "%s: TETRA nach %.2f s (%s)", n, h.firstAt, names(h.kindSet, kKind).c_str());
        CHECK(h.tetra.size() >= 2 && h.tetra.front().kind == E::Start && h.tetra.back().kind == E::End && h.tetra.front().src == 2621001 && h.tetra.front().dst == 9 && h.tetra.front().encrypted == (enc == 1),
              "%s: Ruf mit Rufer und Gruppe", n);
        CHECK(enc ? h.peak == 0 : h.tetraFrames >= 195 && h.peak > 0.1f, "%s: %.2f von 4 s zu hören, Spitze %.2f", n, h.tetraFrames / 50., h.peak);
        CHECK(h.kinds.back() < 0 && fmBlocks(h) == 0, "%s: danach losgelassen, nie FM", n);
    }
    {
        tetravtx::Tx tx;
        tetravtx::base(tx, 8, {{3, 2, tetravtx::coded(4)}}, rng);
        Heard h = listen(iq(tx, 0.05f));
        CHECK(h.kindSet == std::set<int>{VoiceAuto::TetraTalk} && h.sysSet == std::set<int>{VoiceAuto::Tetra}, "Basisstation: erst das Netz, dann TETRA (%s, %s)", names(h.sysSet, kSys).c_str(), names(h.kindSet, kKind).c_str());
        CHECK(h.tetraFrames >= 190 && h.tetra.front().slot == 3 && h.peak > 0.1f, "Basisstation: %.2f von 4 s aus Zeitschlitz %d", h.tetraFrames / 50., h.tetra.empty() ? 0 : h.tetra.front().slot);
        CHECK(h.systems.back() == VoiceAuto::Tetra || h.systems.back() < 0, "Basisstation: danach wieder das Netz");
    }
}

static void cost(const std::vector<std::string>& dmrFiles) {
    printf("Rechenzeit je Sekunde Signal (Empfänger + Decoder):\n");
    auto noise = noiseIq(20, 0.3f);
    auto time = [&](const std::vector<uint8_t>& iq, const std::function<void(AnalogRx&)>& setup, VoiceAuto* va) {
        AudioOut ao;
        AnalogRx rx(ao);
        rx.setInputRate(AnalogRx::kNarrowRate);
        rx.setOffset(kOff);
        rx.setDemod(Demod::NFM, 12500);
        rx.setSquelch(-200.f);
        DstarDecoder ds; YsfDecoder ys; M17Decoder m17; TetraDecoder te; TetrapolDecoder tp; P25Decoder p25; P25VoiceDecoder p25v; P25Phase2Decoder p25p2; TetraVoice tv;
        if (va) {
            VoiceAuto::Decoders d;
            d.dmr = &rx.dmr; d.dpmr = &rx.dpmr; d.nxdn48 = &rx.nxdn; d.nxdn96 = &rx.nxdnHi;
            d.dstar = &ds; d.ysf = &ys; d.m17 = &m17; d.tetra = &te; d.tetrapol = &tp; d.p25 = &p25; d.p25Voice = &p25v; d.p25Phase2 = &p25p2; d.tetraVoice = &tv;
            va->start(kAuto, d);
            rx.setVoiceAuto([&](const cf* pre, const cf* chan, const float* disc, size_t n, int hz, bool carrier) { va->feed(pre, chan, disc, n, hz, carrier); },
                            [&](int k) { return va->plays(k); }, [&] { return va->fm(); });
        }
        setup(rx);
        auto t0 = std::chrono::steady_clock::now();
        for (size_t i = 0; i < iq.size(); i += 16384) {
            rx.onSamples(iq.data() + i, std::min<size_t>(16384, iq.size() - i));
            rx.dmr.poll(); rx.dpmr.poll(); rx.nxdn.poll(); rx.nxdnHi.poll(); ds.poll(); ys.poll(); m17.poll();
        }
        const double s = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
        return s * 1000 / ((double)iq.size() / 2 / kFs);
    };
    const double fm = time(noise, [](AnalogRx&) {}, nullptr);
    const double one = time(noise, [](AnalogRx& rx) { rx.setDmrDecoder(true); }, nullptr);
    VoiceAuto va;
    const double detect = time(noise, [](AnalogRx&) {}, &va);
    double locked = -1;
    if (!dmrFiles.empty()) {
        auto d = netid::dmrDev(dmrFiles[0]);
        std::vector<double> longer;
        for (int r = 0; r < 4; r++) longer.insert(longer.end(), d.begin(), d.end());
        auto iq = fmIq(longer, 0, 0.02f, rng);
        const double dmrOnly = time(iq, [](AnalogRx& rx) { rx.setDmrDecoder(true); }, nullptr);
        VoiceAuto vb;
        locked = time(iq, [](AnalogRx&) {}, &vb);
        printf("   DMR-Signal: DMR allein %.1f ms/s, Auto (DMR gefunden) %.1f ms/s\n", dmrOnly, locked);
        CHECK(locked < dmrOnly * 1.6 + 2, "gefunden kostet Auto kaum mehr als der eine Decoder");
    }
    printf("   Rauschen: nur NFM %.1f ms/s, DMR allein %.1f ms/s, Auto suchend (9 Decoder, Vorprüfung) %.1f ms/s\n", fm, one, detect);
    CHECK(detect < 1000 * 0.25, "suchend unter einem Viertel der Echtzeit auf diesem Rechner");
}

int main(int argc, char** argv) {
    setvbuf(stdout, nullptr, _IOLBF, 0);
    std::vector<std::string> dmrFiles;
    for (int i = 1; i < argc; i++) dmrFiles.push_back(argv[i]);
    eachModeAlone(dmrFiles);
    dvSpeech(dmrFiles);
    nothing();
    networks();
    tetraSpeech();
    sequence(dmrFiles);
    fmFallback(dmrFiles);
    nxdnOnly(dmrFiles);
    narrowFilter();
    cost(dmrFiles);
    printf(fails ? "VOICEAUTO TEST FAILED (%d)\n" : "voiceauto: all checks passed\n", fails);
    return fails ? 1 : 0;
}
