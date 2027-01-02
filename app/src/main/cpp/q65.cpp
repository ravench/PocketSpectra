// SPDX-License-Identifier: GPL-3.0-or-later
// Q65 receiver: symbol spectra, synchronization, averaging and the attempts to decode, see q65.h.
#include "q65.h"
#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdlib>
#include <cstring>

// the names the build gives to ft8_lib's copy of KISS FFT, see CMakeLists.txt
#define kiss_fft ft8_kiss_fft
#define kiss_fft_alloc ft8_kiss_fft_alloc
extern "C" {
#include <fft/kiss_fft.h>
#include <fft/kiss_fftr.h>
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wunused-function"
#include <q65/q65.h>
#pragma GCC diagnostic pop
#include <q65/qra15_65_64_irr_e23.h>
}

namespace q65 {

const int kSyncAt[kSync] = {0, 8, 11, 12, 14, 21, 22, 25, 26, 32, 34, 37, 45, 49, 54, 59, 61, 65, 68, 73, 75, 84};

namespace {
constexpr int kTones = 64;
constexpr int kTimeOsr = 8;       // spectra per symbol
constexpr int kFreqOsr = 2;       // bins of the spectra per symbol rate
constexpr double kLoHz = 150, kHiHz = 3300;  // what an SSB receiver passes
constexpr float kClip = 20;       // times the noise: more says nothing about a symbol, it may be interference
constexpr float kMinSync = 4.5f;  // standard deviations a synchronization must stand out
constexpr int kMaxCandidates = 100, kMaxFailures = 12;  // a strong signal is a candidate at each of its tones
constexpr int kIterations = 60;
constexpr int kMaxAverage = 8;    // slots, older ones fade out

// Spread (Hz times symbol length, 90 % of the energy) the symbol probabilities are computed for, one after the other.
constexpr float kSpread[] = {0.6f, 2.f, 4.5f, 10.f, 22.f, 45.f};

struct Candidate {
    int bin, row;  // of the lowest tone in the first symbol
    int width;     // bins added up
    float sync;
};

float quantile(std::vector<float> v, double q) {
    if (v.empty()) return 0;
    auto at = v.begin() + (long)std::min((double)v.size() - 1, q * (double)v.size());
    std::nth_element(v.begin(), at, v.end());
    return *at;
}

// For the synchronization: more than kClip counts little, but a strong signal keeps its peak in time and frequency.
float soften(float v) { return v <= kClip ? v : kClip * (1 + std::log(v / kClip)); }

bool isSync(int symbol) { return std::binary_search(kSyncAt, kSyncAt + kSync, symbol); }

// "CQ" as the first word of a standard message: the 29 bits of it and the message type
struct CqMask {
    int mask[13], value[13];
    CqMask() {
        int m[78] = {}, v[78] = {};
        for (int i = 0; i < 29; i++) m[i] = 1;
        v[26] = 1;
        for (int i = 74; i < 78; i++) m[i] = 1;
        v[76] = 1;
        for (int s = 0; s < 13; s++) {
            mask[s] = value[s] = 0;
            for (int b = 0; b < 6; b++) {
                mask[s] = mask[s] * 2 + m[s * 6 + b];
                value[s] = value[s] * 2 + v[s * 6 + b];
            }
        }
    }
};
}  // namespace

struct Decoder::Impl {
    const Mode mode;
    const std::atomic<bool>& cancel;
    const int sym, hop, spacing;  // samples per symbol, samples per row, bins between two tones
    const int lo, hi, cols;       // bins of half the symbol rate
    const int first, last;        // rows the first symbol may start in
    int rows;
    q65_codec_ds codec{};
    kiss_fftr_cfg rowFft;
    kiss_fft_cfg symFft;
    std::vector<float> grid;    // [rows][cols], noise = 1
    std::vector<float> base;    // noise per column
    std::vector<float> level;   // average per column
    float noiseBeside = 1;      // what symbolEnergy took as noise, in units of base
    std::vector<float> avg[2];  // slots with an even and an odd number: the two stations of a contact take turns
    std::vector<int> count[2];  // how many of them, per column
    int64_t lastSlot[2] = {-1, -1};

    Impl(Mode m, const std::atomic<bool>& stop)
        : mode(m), cancel(stop), sym(m.symbol()), hop(sym / kTimeOsr), spacing(kFreqOsr << m.submode),
          lo((int)(kLoHz / m.baud() * kFreqOsr)), hi((int)(kHiHz / m.baud() * kFreqOsr)), cols(hi - lo),
          first((int)std::max(0.0, (m.start() - 1.0) * kRate / hop)),
          // moon bounce arrives 2.5 s late; the shortest slot has no room for it
          last((int)((m.start() + (m.period == 15 ? 1.4 : 3.5)) * kRate / hop)) {
        rows = std::min((m.period * kRate - sym) / hop + 1, last + (kSymbols - 1) * kTimeOsr + 1);
        q65_init(&codec, &qra15_65_64_irr_e23);
        rowFft = kiss_fftr_alloc(kFreqOsr * sym, 0, nullptr, nullptr);
        symFft = kiss_fft_alloc(sym, 0, nullptr, nullptr);
        for (int i = 0; i < 2; i++) {
            avg[i].assign((size_t)rows * (size_t)cols, 0.f);
            count[i].assign((size_t)cols, 0);
        }
    }
    ~Impl() {
        q65_free(&codec);
        free(rowFft);
        free(symFft);
    }

    // Power spectra over the slot, divided by the noise.
    void spectra(const float* x) {
        grid.assign((size_t)rows * (size_t)cols, 0.f);
        std::vector<float> in((size_t)(kFreqOsr * sym), 0.f);
        std::vector<kiss_fft_cpx> out((size_t)(kFreqOsr * sym / 2 + 1));
        std::vector<float> mean((size_t)cols, 0.f);
        for (int r = 0; r < rows; r++) {
            std::copy(x + r * hop, x + r * hop + sym, in.begin());
            kiss_fftr(rowFft, in.data(), out.data());
            float* g = &grid[(size_t)r * (size_t)cols];
            for (int i = 0; i < cols; i++) {
                const kiss_fft_cpx c = out[(size_t)(lo + i)];
                g[i] = c.r * c.r + c.i * c.i;
                mean[(size_t)i] += g[i] / (float)rows;
            }
        }
        level = mean;
        // the noise around each column: signals are narrow or present for a small part of the time
        base.resize((size_t)cols);
        const int around = std::max(20, (int)(60 / mode.baud() * kFreqOsr));
        for (int i = 0; i < cols; i += 4) {
            const float q = quantile({mean.begin() + std::max(0, i - around), mean.begin() + std::min(cols, i + around)}, 0.4) + 1e-12f;
            for (int k = i; k < std::min(cols, i + 4); k++) base[(size_t)k] = q;
        }
        for (int r = 0; r < rows; r++)
            for (int i = 0; i < cols; i++) grid[(size_t)r * (size_t)cols + (size_t)i] /= base[(size_t)i];
    }

    // Where the 22 symbols of the lowest tone stand out, the best first.
    std::vector<Candidate> search(const std::vector<float>& g) const {
        std::vector<Candidate> all;
        std::vector<float> mean((size_t)cols, 0.f), sum((size_t)cols), run((size_t)cols + 1);
        for (int r = 0; r < rows; r++)
            for (int i = 0; i < cols; i++) mean[(size_t)i] += soften(g[(size_t)r * (size_t)cols + (size_t)i]) / (float)rows;
        const int widths[3] = {1, 1 + spacing, 1 + spacing * 2};
        // highest place of the lowest tone: a little of the upper end may be cut off
        const int top = std::min(cols, (int)(std::max(1700.0, 3200 - 0.9 * mode.width()) / mode.baud() * kFreqOsr) - lo);
        std::vector<float> best[3];
        std::vector<int> at[3];
        for (int w = 0; w < 3; w++) {
            best[w].assign((size_t)top, -1e9f);
            at[w].assign((size_t)top, 0);
        }
        for (int r = first; r <= last; r++) {
            std::fill(sum.begin(), sum.end(), 0.f);
            for (int k : kSyncAt) {
                const int row = r + k * kTimeOsr;
                if (row >= rows) continue;
                const float* s = &g[(size_t)row * (size_t)cols];
                for (int i = 0; i < cols; i++) sum[(size_t)i] += soften(s[i]) - mean[(size_t)i];
            }
            run[0] = 0;
            for (int i = 0; i < cols; i++) run[(size_t)i + 1] = run[(size_t)i] + sum[(size_t)i];
            for (int w = 0; w < 3; w++) {
                const int h = widths[w] / 2;
                for (int i = h; i + h < cols && i < top; i++) {
                    const float v = run[(size_t)(i + h + 1)] - run[(size_t)(i - h)];
                    if (v > best[w][(size_t)i]) {
                        best[w][(size_t)i] = v;
                        at[w][(size_t)i] = r;
                    }
                }
            }
        }
        for (int w = 0; w < 3; w++) {
            const int h = widths[w] / 2;
            const std::vector<float> v(best[w].begin() + h, best[w].end());
            const float mid = quantile(v, 0.5), dev = quantile(v, 0.84) - mid + 1e-9f;
            for (int i = h; i < top; i++) {
                const float z = (best[w][(size_t)i] - mid) / dev;
                if (z >= kMinSync) all.push_back({i, at[w][(size_t)i], widths[w], z});
            }
        }
        std::sort(all.begin(), all.end(), [](const Candidate& a, const Candidate& b) { return a.sync > b.sync; });
        std::vector<Candidate> out;
        for (const Candidate& c : all) {
            if (std::any_of(out.begin(), out.end(), [&](const Candidate& o) { return std::abs(o.bin - c.bin) <= std::max(2, spacing); })) continue;
            out.push_back(c);
            if (out.size() == kMaxCandidates) break;
        }
        return out;
    }

    int binsPerSymbol() const { return kTones * (2 + (1 << mode.submode)); }

    // Energies around the tones of the data symbols, at any frequency (Hz) and time (samples).
    void energies(const float* x, size_t n, double freq, long start, std::vector<float>& s3) const {
        const int width = binsPerSymbol(), shift = (1 << mode.submode) - kTones;
        s3.assign((size_t)(width * kData), 1.f);
        std::vector<kiss_fft_cpx> in((size_t)sym), out((size_t)sym);
        const std::complex<double> step = std::polar(1.0, -2 * M_PI * freq / kRate);
        int d = 0;
        for (int k = 0; k < kSymbols; k++) {
            if (isSync(k)) continue;
            float* row = &s3[(size_t)(width * d++)];
            const long from = start + (long)k * sym;
            if (from < 0 || from + sym > (long)n) continue;
            std::complex<double> ph(1, 0);
            for (int i = 0; i < sym; i++, ph *= step) in[(size_t)i] = {x[from + i] * (float)ph.real(), x[from + i] * (float)ph.imag()};
            kiss_fft(symFft, in.data(), out.data());
            for (int j = 0; j < width; j++) {
                const int b = j + shift;
                const int col = (int)std::lround((freq / mode.baud() + b) * kFreqOsr) - lo;
                if (col < 0 || col >= cols) continue;  // outside of the audio: as noise
                const kiss_fft_cpx c = out[(size_t)((b + sym) % sym)];
                row[j] = (c.r * c.r + c.i * c.i) / base[(size_t)col];
            }
        }
    }

    // The same from the averaged spectra.
    void energies(const std::vector<float>& g, const Candidate& c, std::vector<float>& s3) const {
        const int width = binsPerSymbol(), shift = (1 << mode.submode) - kTones;
        s3.assign((size_t)(width * kData), 1.f);
        int d = 0;
        for (int k = 0; k < kSymbols; k++) {
            if (isSync(k)) continue;
            float* row = &s3[(size_t)(width * d++)];
            const int r = c.row + k * kTimeOsr;
            if (r >= rows) continue;
            for (int j = 0; j < width; j++) {
                const int col = c.bin + (j + shift) * kFreqOsr;
                if (col >= 0 && col < cols) row[j] = g[(size_t)r * (size_t)cols + (size_t)col];
            }
        }
    }

    // Limits interference: single peaks, and carriers that are the strongest bin of many symbols.
    void clean(std::vector<float>& s3) const {
        const int width = binsPerSymbol();
        std::vector<int> peaks((size_t)width, 0);
        for (int d = 0; d < kData; d++) {
            float* row = &s3[(size_t)(d * width)];
            peaks[(size_t)(std::max_element(row, row + width) - row)]++;
            for (int j = 0; j < width; j++) row[j] = std::min(row[j], kClip);
        }
        for (int j = 0; j < width; j++)
            if (peaks[(size_t)j] > 15)
                for (int d = 0; d < kData; d++) s3[(size_t)(d * width + j)] = 1;
    }

    // Energy of a symbol in units of the noise density: the tones that were sent with as much of their
    // surroundings as Doppler has spread them over, against the bins beside.
    double symbolEnergy(const std::vector<float>& s3, const int* word) {
        const int width = binsPerSymbol(), most = std::min(kTones / 2, 4 << mode.submode);
        std::vector<double> ring((size_t)most + 1, 0.0);  // by distance from the tone
        double total = 0;
        for (float v : s3) total += v;
        for (int d = 0; d < kData; d++) {
            const float* tone = &s3[(size_t)(d * width + kTones + (word[d] << mode.submode))];
            ring[0] += tone[0];
            for (int k = 1; k <= most; k++) ring[(size_t)k] += tone[k] + tone[-k];
        }
        double in = 0, best = 0, sure = -1e9;
        for (int side = 0; side <= most; side++) {
            in += ring[(size_t)side];
            if (side == 0) continue;
            const int bins = 2 * side + 1;
            const double noise = (total - in) / ((double)kData * (width - bins)), es = in / kData / noise - bins;
            if (es - 2 * std::sqrt((double)bins / kData) > sure) {
                sure = es - 2 * std::sqrt((double)bins / kData);
                best = es;
                noiseBeside = (float)noise;
            }
        }
        return best;
    }

    // Tries the code on the energies of [periods] averaged slots.
    bool decodeSymbols(const std::vector<float>& raw, int periods, Decode& out) {
        static const CqMask cq;
        std::vector<float> s3 = raw;
        clean(s3);
        float ix[kTones * kData];
        int word[kData], msg[13];
        for (const float spread : kSpread) {
            if (spread > 6.f * (float)(1 << mode.submode) || cancel) break;
            if (q65_intrinsics_fastfading(&codec, ix, s3.data(), mode.submode, spread, 1) < 0) return false;
            // the slots are independent: their probabilities multiply
            if (periods > 1)
                for (int d = 0; d < kData; d++) {
                    float sum = 0;
                    for (int j = 0; j < kTones; j++) sum += ix[d * kTones + j] = std::pow(std::max(ix[d * kTones + j], 1e-30f), (float)periods);
                    for (int j = 0; j < kTones; j++) ix[d * kTones + j] /= sum;
                }
            for (int ap = 0; ap < 2; ap++) {
                if (q65_decode(&codec, word, msg, ix, ap ? cq.mask : nullptr, ap ? cq.value : nullptr, kIterations) < 0) continue;
                if (std::all_of(msg, msg + 13, [](int v) { return v == 0; }) || (msg[12] & 1)) continue;
                out.payload.fill(0);
                for (int b = 0; b < 77; b++)
                    if (msg[b / 6] >> (5 - b % 6) & 1) out.payload[(size_t)(b / 8)] |= (uint8_t)(0x80 >> (b % 8));
                out.snr = (float)(10 * std::log10(std::max(symbolEnergy(raw, word), 0.1)) - 10 * std::log10(2500 / mode.baud()));
                out.periods = periods;
                return true;
            }
        }
        return false;
    }

    // Power in the symbols of the lowest tone at exactly this place.
    double syncPower(const float* x, size_t n, double freq, long start) const {
        double sum = 0;
        const std::complex<float> step = std::polar(1.f, (float)(-2 * M_PI * freq / kRate));
        for (int k : kSyncAt) {
            const long from = start + (long)k * sym;
            if (from < 0 || from + sym > (long)n) continue;
            std::complex<float> ph(1, 0), acc(0, 0);
            for (int i = 0; i < sym; i++) {
                acc += x[from + i] * ph;
                ph = {ph.real() * step.real() - ph.imag() * step.imag(), ph.real() * step.imag() + ph.imag() * step.real()};
            }
            sum += std::norm(acc);
        }
        return sum;
    }

    bool decodeSingle(const float* x, size_t n, const Candidate& c, Decode& out) {
        struct Place {
            double freq;
            long start;
            double power;
        };
        std::vector<Place> places;
        const double f0 = (c.bin + lo) * mode.baud() / kFreqOsr;
        const long t0 = (long)c.row * hop;
        if (c.width == 1) {
            const int around = c.sync > 12 ? 4 : 1;  // the limit in the spectra blurs the place of a strong signal
            for (int df = -1; df <= 1; df++)
                for (int dt = -around; dt <= around; dt++) {
                    const double f = f0 + df * 0.25 * mode.baud();
                    const long t = t0 + dt * hop / 2;
                    places.push_back({f, t, syncPower(x, n, f, t)});
                }
            std::sort(places.begin(), places.end(), [](const Place& a, const Place& b) { return a.power > b.power; });
            places.resize(3);
        } else {
            for (int dt = 0; dt < 3; dt++) places.push_back({f0, t0 + (dt == 0 ? 0 : dt == 1 ? hop : -hop), 0});
        }
        std::vector<float> s3;
        for (const Place& p : places) {
            energies(x, n, p.freq, p.start, s3);
            if (!decodeSymbols(s3, 1, out)) continue;
            if (out.snr + 10 * std::log10(2500 / mode.baud()) > 20) out.snr += strongCorrection(c.bin);
            out.freq = (float)p.freq;
            out.dt = (float)((double)p.start / kRate - mode.start());
            return true;
        }
        return false;
    }

    // A strong signal raises the noise it is measured against: its symbols leak into the bins beside. dB to add,
    // from the noise beside the whole signal.
    float strongCorrection(int bin) const {
        const int around = std::max(20, (int)(100 / mode.baud() * kFreqOsr)), gap = 4 + spacing, end = bin + 65 * spacing + gap;
        std::vector<float> beside;
        for (int i = std::max(0, bin - gap - around); i < bin - gap; i++) beside.push_back(level[(size_t)i]);
        for (int i = end; i < std::min(cols, end + around); i++) beside.push_back(level[(size_t)i]);
        if (beside.size() < 20) return 0;
        const float in = quantile({base.begin() + bin, base.begin() + std::min(cols, bin + 65 * spacing)}, 0.5);
        return std::max(0.f, 10 * std::log10(noiseBeside * in / (quantile(beside, 0.4) + 1e-12f)));
    }

    // Columns a signal at [bin] takes up.
    std::pair<int, int> span(int bin) const { return {std::max(0, bin - spacing), std::min(cols, bin + 66 * spacing)}; }

    std::vector<Decode> decode(const float* audio, size_t n, int64_t slotMs) {
        std::vector<Decode> out;
        std::vector<float> full;
        const size_t want = (size_t)(mode.period * kRate);
        if (n < want) {
            full.assign(audio, audio + n);
            full.resize(want, 0.f);
            audio = full.data();
        }
        spectra(audio);
        const int64_t slot = slotMs / (mode.period * 1000);
        const int turn = (int)(slot & 1);
        std::vector<std::pair<int, int>> done;
        auto add = [&](const Candidate& c, const Decode& d) {
            done.push_back(span(c.bin));
            if (std::none_of(out.begin(), out.end(), [&](const Decode& o) { return o.payload == d.payload; })) out.push_back(d);
        };
        auto taken = [&](const Candidate& c) {
            return std::any_of(done.begin(), done.end(), [&](const std::pair<int, int>& s) { return c.bin >= s.first && c.bin < s.second; });
        };
        int failures = 0;
        for (const Candidate& c : search(grid)) {
            if (cancel) return {};
            if (failures >= kMaxFailures) break;
            if (taken(c)) continue;
            Decode d;
            if (decodeSingle(audio, want, c, d)) add(c, d);
            else failures++;
        }

        // averaging: a pause of a few minutes ends it, and so does a message that was read
        std::vector<float>& a = avg[turn];
        std::vector<int>& cnt = count[turn];
        if (lastSlot[turn] >= 0 && (slot <= lastSlot[turn] || slot - lastSlot[turn] > 6)) std::fill(cnt.begin(), cnt.end(), 0);
        lastSlot[turn] = slot;
        auto forget = [&](size_t from) {
            for (size_t s = from; s < done.size(); s++) std::fill(cnt.begin() + done[s].first, cnt.begin() + done[s].second, 0);
        };
        for (int& k : cnt) k = std::min(k + 1, kMaxAverage);
        for (int r = 0; r < rows; r++) {
            float *to = &a[(size_t)r * (size_t)cols], *g = &grid[(size_t)r * (size_t)cols];
            for (int i = 0; i < cols; i++) to[i] += (g[i] - to[i]) / (float)cnt[(size_t)i];
        }
        forget(0);
        if (*std::max_element(cnt.begin(), cnt.end()) < 2) return out;
        failures = 0;
        for (const Candidate& c : search(a)) {
            if (failures >= kMaxFailures) break;
            if (cnt[(size_t)c.bin] < 2 || taken(c)) continue;
            Decode d;
            std::vector<float> s3;
            energies(a, c, s3);
            if (!decodeSymbols(s3, cnt[(size_t)c.bin], d)) {
                failures++;
                continue;
            }
            d.freq = (float)((c.bin + lo) * mode.baud() / kFreqOsr);
            d.dt = (float)((double)c.row * hop / kRate - mode.start());
            const size_t from = done.size();
            add(c, d);
            forget(from);
        }
        return out;
    }
};

Decoder::Decoder(Mode mode) : mode_(mode), p_(new Impl(mode, cancel_)) {}
Decoder::~Decoder() = default;
std::vector<Decode> Decoder::decode(const float* audio, size_t n, int64_t slotMs) { return p_->decode(audio, n, slotMs); }

void encode(const uint8_t payload[10], int tones[kSymbols]) {
    int msg[13] = {}, word[kData];
    for (int b = 0; b < 77; b++)
        if (payload[b / 8] & (0x80 >> (b % 8))) msg[b / 6] |= 1 << (5 - b % 6);
    q65_codec_ds codec;
    q65_init(&codec, &qra15_65_64_irr_e23);
    q65_encode(&codec, word, msg);
    q65_free(&codec);
    int d = 0;
    for (int k = 0; k < kSymbols; k++) tones[k] = isSync(k) ? 0 : 1 + word[d++];
}

}  // namespace q65
