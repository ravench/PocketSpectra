// SPDX-License-Identifier: GPL-2.0-or-later
// The searches' spectrum (search_spectrum.h) on synthetic cu8 samples:
//   tone     a tone lands in its bin with its level (same dB scale as the display spectrum), at
//            1.92 MS/s and at other rates (bin width = rate / 4096)
//   burst    a tone on for a quarter of the dwell: the maximum shows its level, the mean 6 dB less;
//            a steady tone has mean and maximum alike
//   retune   a retune (flush) during a dwell drops it; one after the retune skips the samples
//            from before and shows only the new frequency; a newer dwell replaces an older one
//   noise    noise alone: the mean over a 120 ms dwell spreads far less from bin to bin than the
//            display spectrum (3 transforms per frame)
//   cost     no work while no dwell is asked for; time per second of samples during a dwell
// Usage: search_test [tone|burst|retune|noise|cost]
#include "search_spectrum.h"
#include "spectrum.h"
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <random>
#include <string>

static int fails = 0, checks = 0;
static void check(bool ok, const char* fmt, ...) {
  char msg[300];
  va_list ap; va_start(ap, fmt); vsnprintf(msg, sizeof msg, fmt, ap); va_end(ap);
  checks++;
  if (!ok) fails++;
  printf("   %s %s\n", ok ? "ok    " : "FEHLER", msg);
}

// Gaussian numbers from the generator's raw output (Box-Muller): the same on every standard library
struct Gauss {
  std::mt19937 g;
  explicit Gauss(unsigned seed) : g(seed) {}
  double operator()() {
    const double u1 = (g() + 0.5) / 4294967296.0, u2 = (g() + 0.5) / 4294967296.0;
    return std::sqrt(-2 * std::log(u1)) * std::cos(2 * M_PI * u2);
  }
};

// cu8 samples: a tone of amplitude amp (full scale 1) at hz, on while on(i) says so, plus noise (sigma in LSB)
template <class On>
static std::vector<uint8_t> make(double fs, size_t n, double hz, double amp, double sigma, unsigned seed, On on) {
  std::vector<uint8_t> out(2 * n);
  Gauss g(seed);
  for (size_t i = 0; i < n; i++) {
    double re = 0, im = 0;
    if (amp > 0 && on(i)) {
      const double ph = 2 * M_PI * hz * (double)i / fs;
      re = amp * std::cos(ph);
      im = amp * std::sin(ph);
    }
    auto q = [&](double v) { return (uint8_t)std::lround(std::min(255.0, std::max(0.0, 127.4 + 128 * v + sigma * g()))); };
    out[2 * i] = q(re);
    out[2 * i + 1] = q(im);
  }
  return out;
}
static std::vector<uint8_t> make(double fs, size_t n, double hz, double amp, double sigma, unsigned seed) {
  return make(fs, n, hz, amp, sigma, seed, [](size_t) { return true; });
}

// fed in the engine's 16 KiB chunks
static void feed(SearchSpectrum& s, const std::vector<uint8_t>& v, size_t from = 0, size_t to = SIZE_MAX) {
  to = std::min(to, v.size());
  for (size_t i = from; i < to; i += 16384) s.feed(v.data() + i, std::min<size_t>(16384, to - i));
}

static int bin(double hz, double fs) { return (int)std::lround(hz / (fs / SearchSpectrum::N)) + SearchSpectrum::N / 2; }

static void tone() {
  printf("-- tone\n");
  for (double fs : {1920000.0, 2400000.0, 240000.0}) {
    SearchSpectrum s;
    s.setSampleRate((uint32_t)fs);
    const double binHz = fs / SearchSpectrum::N;
    const double hz = 300 * binHz * (fs < 1e6 ? 0.1 : 1);  // on a bin centre
    const int k = bin(hz, fs);
    const auto v = make(fs, (size_t)(fs * 0.12) + 2 * SearchSpectrum::N, hz, 0.5, 2, 1);
    const uint32_t id = s.begin(120);
    feed(s, v);
    std::vector<float> mean(SearchSpectrum::N), mx(SearchSpectrum::N);
    const int r = s.read(id, mean.data(), mx.data());
    int peak = 0;
    for (int i = 0; i < SearchSpectrum::N; i++) if (mean[i] > mean[peak]) peak = i;
    check(r == 1 && peak == k, "%.2f MS/s: tone %.0f Hz in bin %d (expected %d, %.1f Hz per bin)", fs / 1e6, hz, peak, k, binHz);
    // amplitude 0.5 = -6.0 dB, as the display spectrum reads it
    check(std::fabs(mean[k] - (-6.02f)) < 0.5f, "%.2f MS/s: level %.2f dB (expected -6.0)", fs / 1e6, mean[k]);
  }
  // the display spectrum on the same samples reads the same level
  Spectrum d;
  d.setSampleRate(1920000);
  const double hz = 300 * 1920000.0 / Spectrum::N;
  const auto v = make(1920000, 1920000 / 5, hz, 0.5, 2, 2);
  for (size_t i = 0; i < v.size(); i += 16384) d.feed(v.data() + i, std::min<size_t>(16384, v.size() - i));
  std::vector<float> f(Spectrum::N);
  d.peek(f.data());
  check(std::fabs(f[Spectrum::N / 2 + 300] - (-6.02f)) < 0.5f, "display spectrum: the same tone at %.2f dB", f[Spectrum::N / 2 + 300]);
}

static void burst() {
  printf("-- burst\n");
  const double fs = 1920000, hz = 200000;
  const size_t n = (size_t)(fs * 0.12);
  const int k = bin(hz, fs);
  std::vector<float> mean(SearchSpectrum::N), mx(SearchSpectrum::N);
  {
    SearchSpectrum s;
    const auto v = make(fs, n + 8192, hz, 0.3, 2, 3, [&](size_t i) { return i >= n / 2 && i < n / 2 + n / 4; });
    const uint32_t id = s.begin(120);
    feed(s, v);
    check(s.read(id, mean.data(), mx.data()) == 1, "dwell complete");
    const float d = mx[k] - mean[k];
    check(std::fabs(mx[k] - 20 * std::log10(0.3f)) < 0.7f, "burst: maximum %.1f dB (tone level %.1f dB)", mx[k], 20 * std::log10(0.3f));
    check(d > 5.0f && d < 7.5f, "burst on a quarter of the dwell: maximum %.1f dB above the mean (expected about 6)", d);
  }
  {
    SearchSpectrum s;
    const auto v = make(fs, n + 8192, hz, 0.3, 2, 4);
    const uint32_t id = s.begin(120);
    feed(s, v);
    s.read(id, mean.data(), mx.data());
    check(mx[k] - mean[k] < 0.5f, "steady tone: maximum %.2f dB above the mean", mx[k] - mean[k]);
  }
}

static void retune() {
  printf("-- retune\n");
  const double fs = 1920000, f1 = 250000, f2 = -350000;
  const size_t n = (size_t)(fs * 0.12);
  std::vector<float> mean(SearchSpectrum::N), mx(SearchSpectrum::N);
  SearchSpectrum s;
  const auto a = make(fs, n, f1, 0.3, 2, 5), b = make(fs, n + 65536, f2, 0.3, 2, 6);
  uint32_t id = s.begin(120);
  feed(s, a, 0, a.size() / 2);
  check(s.read(id, mean.data(), mx.data()) == 0, "half a dwell: still running");
  s.flush(0);
  feed(s, a, a.size() / 2);
  check(s.read(id, mean.data(), mx.data()) == -1, "retuned during the dwell: dropped");
  // retune, then a dwell: the samples still in flight from the old frequency are skipped
  const int skip = 30000;
  std::vector<uint8_t> mixed(a.begin(), a.begin() + 2 * skip);
  mixed.insert(mixed.end(), b.begin(), b.end());
  s.flush(skip);
  id = s.begin(120);
  feed(s, mixed);
  check(s.read(id, mean.data(), mx.data()) == 1, "dwell after the retune complete");
  const int k1 = bin(f1, fs), k2 = bin(f2, fs);
  check(mx[k1] < -45 && mean[k2] > -12, "only the new frequency: old %.1f dB, new %.1f dB", mx[k1], mean[k2]);
  // a newer dwell replaces an older one; the result stays readable until the next begin()
  const uint32_t old = s.begin(120), newer = s.begin(60);
  feed(s, b);
  check(s.read(old, mean.data(), mx.data()) == -1 && s.read(newer, mean.data(), mx.data()) == 1 && s.read(newer, mean.data(), mx.data()) == 1,
        "older dwell dropped by a newer one, the newer one read twice");
  s.setSampleRate(2400000);
  check(s.read(newer, mean.data(), mx.data()) == 1, "a finished dwell survives a rate change");
  id = s.begin(120);
  s.setSampleRate(1920000);
  check(s.read(id, mean.data(), mx.data()) == -1, "a rate change drops a dwell asked for");
}

// Spread of the dB values over the usable bins of a window (151..667 kHz each side of the centre)
static double spread(const std::vector<float>& v, double fs) {
  const int n = (int)v.size();
  double s = 0, s2 = 0;
  int c = 0;
  for (int i = 0; i < n; i++) {
    const double off = std::fabs((i - n / 2) * fs / n);
    if (off < 151000 || off > 667000) continue;
    s += v[i]; s2 += (double)v[i] * v[i]; c++;
  }
  const double m = s / c;
  return std::sqrt(s2 / c - m * m);
}

static void noise() {
  printf("-- noise\n");
  const double fs = 1920000;
  const auto v = make(fs, (size_t)(fs * 0.25), 0, 0, 8, 7);
  SearchSpectrum s;
  std::vector<float> mean(SearchSpectrum::N), mx(SearchSpectrum::N);
  const uint32_t id = s.begin(120);
  feed(s, v);
  s.read(id, mean.data(), mx.data());
  Spectrum d;
  d.setSampleRate((uint32_t)fs);
  for (size_t i = 0; i < v.size(); i += 16384) d.feed(v.data() + i, std::min<size_t>(16384, v.size() - i));
  std::vector<float> f(Spectrum::N);
  d.peek(f.data());
  const double sd = spread(mean, fs), sdMax = spread(mx, fs), sdDisp = spread(f, fs);
  // 57 transforms against 3: theory sqrt(57/3) = 4.4 times less
  check(sd < sdDisp / 3, "noise alone, spread over the bins: search mean %.2f dB, display %.2f dB (%.1f times less)", sd, sdDisp, sdDisp / sd);
  check(sd < 0.8, "search mean spread %.2f dB (expected about 0.6 for 57 transforms)", sd);
  printf("   noise alone: spread of the maximum %.2f dB\n", sdMax);
}

static void cost() {
  printf("-- cost\n");
  const double fs = 1920000;
  const auto v = make(fs, (size_t)fs, 300000, 0.1, 6, 8);
  SearchSpectrum s;
  auto t0 = std::chrono::steady_clock::now();
  for (int r = 0; r < 5; r++) feed(s, v);
  auto t1 = std::chrono::steady_clock::now();
  std::vector<float> mean(SearchSpectrum::N), mx(SearchSpectrum::N);
  double busy = 0;
  int dwells = 0;
  for (int r = 0; r < 5; r++) {
    // back-to-back dwells of 120 ms over one second of samples
    size_t pos = 0;
    while (pos < v.size()) {
      const uint32_t id = s.begin(120);
      auto a = std::chrono::steady_clock::now();
      while (pos < v.size() && s.read(id, mean.data(), mx.data()) == 0) {
        s.feed(v.data() + pos, std::min<size_t>(16384, v.size() - pos));
        pos += 16384;
      }
      busy += std::chrono::duration<double>(std::chrono::steady_clock::now() - a).count();
      dwells++;
    }
  }
  const double idle = std::chrono::duration<double>(t1 - t0).count() / 5;
  busy /= 5;
  printf("   per second of samples at 1.92 MS/s: idle %.3f ms, dwelling all the time %.1f ms (%d dwells)\n", idle * 1e3, busy * 1e3, dwells / 5);
  check(idle < busy / 100, "no work while no dwell is asked for");
}

int main(int argc, char** argv) {
  const std::string only = argc > 1 ? argv[1] : "";
  if (only.empty() || only == "tone") tone();
  if (only.empty() || only == "burst") burst();
  if (only.empty() || only == "retune") retune();
  if (only.empty() || only == "noise") noise();
  if (only.empty() || only == "cost") cost();
  printf("   %d/%d checks passed\n", checks - fails, checks);
  return fails ? 1 : 0;
}
