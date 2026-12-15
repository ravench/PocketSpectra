// Own RDS transmitter (groups 0A/2A/4A, CRC + offset words, differential + biphase coding,
// BPSK on 57 kHz locked to the pilot) inside a full FM stereo multiplex, FM-modulated as
// RTL-SDR cu8 at 1.92 MS/s, decoded by AnalogRx -> RdsDecoder.
// Usage: rds_test <noise sigma> <seconds> <tuning error Hz> [RDS share] [harsh] [gap samples] [dynps]
// dynps 1: dynamic PS like SRF 1 (the name changes every 12 segments, in the middle of a PS cycle);
// after the first 10 s (until a name is confirmed) no PS shown may mix two names.
// Also measured: time from the start of RDS to the PI code, and with a gap (samples dropped at
// 3 s, like a retune of the stick) the groups received in the second after it.
#include "analog_rx.h"
#include <algorithm>
#include <array>
#include <cstdio>
#include <random>
#include <string>
#include <vector>

static uint16_t crc10(uint16_t data) {
  uint32_t w = (uint32_t)data << 10;
  for (int i = 25; i >= 10; i--) if (w >> i & 1) w ^= 0x5B9u << (i - 10);
  return w & 0x3FF;
}
static const uint16_t OFS[5] = {0x0FC, 0x198, 0x168, 0x1B4, 0x350};

int main(int argc, char** argv) {
  double sigma = atof(argv[1]), secs = atof(argv[2]), terr = atof(argv[3]);
  double inj = argc > 4 ? atof(argv[4]) : 0.045;     // RDS deviation share (0.027 = 2 kHz)
  int harsh = argc > 5 ? atoi(argv[5]) : 0;          // loud music-like audio + multipath echo
  size_t gap = argc > 6 ? (size_t)atol(argv[6]) : 0;  // samples dropped at 3 s
  int dynps = argc > 7 ? atoi(argv[7]) : 0;
  const char ps2[9] = {'L','U','C','K','Y',' ',' ',' ',0};
  // music-like audio: 40 tones with random phases, L and R different
  std::vector<double> tf, tpL, tpR; std::mt19937 ar(11); std::uniform_real_distribution<double> ud(0, 1);
  for (int i = 0; i < 40; i++) { tf.push_back(60 * pow(250.0, ud(ar))); tpL.push_back(2 * M_PI * ud(ar)); tpR.push_back(2 * M_PI * ud(ar)); }
  const uint16_t PI = 0xD3C2;
  const int PTY = 10;  // Pop Music
  // PS "Radio Wü" (ü = 0x99 in the RDS character set)
  const char ps[9] = {'R','a','d','i','o',' ','W',(char)0x99,0};
  std::string rt = "Spectra RDS-Test: Gr\x99\x8D" "e aus K\x97ln\r";
  std::vector<std::array<uint16_t,4>> groups;
  for (int cycle = 0; cycle < 20; cycle++) {
    for (int a = 0; a < 4; a++) {
      uint16_t b = (0 << 12) | (0 << 11) | (1 << 10) | (PTY << 5) | (0 << 4) | (1 << 3) | ((a == 3) << 2) | a;
      uint16_t c = ((uint16_t)(1 + 15 * a) << 8) | (uint16_t)(2 + 15 * a);  // AF codes
      const char* p = dynps && ((cycle * 4 + a + 2) / 12) % 2 ? ps2 : ps;  // held 3 cycles, switches at segment 2
      groups.push_back({PI, b, c, (uint16_t)((uint8_t)p[2*a] << 8 | (uint8_t)p[2*a+1])});
    }
    for (int a = 0; a < 16; a++) {
      auto ch = [&](int i) -> uint16_t { return i < (int)rt.size() ? (uint8_t)rt[i] : ' '; };
      uint16_t b = (2 << 12) | (1 << 10) | (PTY << 5) | (0 << 4) | a;
      groups.push_back({PI, b, (uint16_t)(ch(4*a) << 8 | ch(4*a+1)), (uint16_t)(ch(4*a+2) << 8 | ch(4*a+3))});
    }
    // 4A clock time: MJD 61364 = 2026-11-20, 13:05 UTC, offset +1 h (2 half hours)
    long mjd = 61364; int h = 13, m = 5, off = 2;
    uint16_t b = (4 << 12) | (1 << 10) | (PTY << 5) | (uint16_t)(mjd >> 15);
    uint16_t c = (uint16_t)(((mjd & 0x7FFF) << 1) | (h >> 4));
    uint16_t d = (uint16_t)(((h & 15) << 12) | (m << 6) | off);
    groups.push_back({PI, b, c, d});
  }
  // bits -> differential
  std::vector<int> bits;
  for (auto& g : groups) for (int k = 0; k < 4; k++) {
    uint32_t w = ((uint32_t)g[k] << 10) | (crc10(g[k]) ^ OFS[k]);
    for (int i = 25; i >= 0; i--) bits.push_back(w >> i & 1);
  }
  std::vector<int> diff(bits.size()); int prev = 0;
  for (size_t i = 0; i < bits.size(); i++) { prev ^= bits[i]; diff[i] = prev; }

  const double fs = 1920000, off = 300000, rb = 1187.5;
  AudioOut ao; AnalogRx rx(ao); rx.setOffset(off); rx.setDemod(Demod::WFM, 180000);
  std::mt19937 rng(7); std::normal_distribution<float> nd(0, (float)sigma);
  size_t n = (size_t)(secs * fs); std::vector<uint8_t> buf(2 * 65536);
  double ph = 0, smooth = 0, t0 = 0.3;  // RDS starts after 0.3 s (bit clock unrelated to block start)
  size_t bi = 0;
  double tPi = -1;
  long g3 = -1, g4 = -1;
  std::vector<std::string> shown;  // every PS the decoder showed after the first 10 s (start-up)
  for (size_t i = 0; i < n; i++) {
    double t = i / fs;
    double L = 0.8 * sin(2 * M_PI * 1000 * t), R = 0.6 * sin(2 * M_PI * 1700 * t);
    if (harsh && harsh != 3) { L = R = 0; for (int k = 0; k < 40; k++) { L += sin(2 * M_PI * tf[k] * t + tpL[k]); R += sin(2 * M_PI * tf[k] * t + tpR[k]); }
      L = std::tanh(L / 4) * 1.05; R = std::tanh(R / 4) * 1.05; }  // compressed, near full scale
    double p = 2 * M_PI * 19000 * t;
    double rds = 0;
    if (t > t0) {
      double tb = (t - t0) * rb; size_t k = (size_t)tb; double fr = tb - k;
      int s = diff[k % diff.size()] ? 1 : -1;
      double v = fr < 0.5 ? s : -s;
      smooth += (v - smooth) * 0.03;  // gentle lowpass of the biphase symbols
      rds = smooth;
    }
    double mpx = 0.8 * ((L + R) / 2 + (L - R) / 2 * sin(2 * p)) + 0.09 * sin(p) + inj * rds * cos(3 * p);
    ph += 2 * M_PI * (off + terr + 75000 * mpx) / fs;
    if (ph > 2 * M_PI) ph -= 2 * M_PI;
    static double hist[64]; static int hp = 0; hist[hp] = ph; int echo = (hp + 64 - 10) % 64; hp = (hp + 1) % 64;  // 5 us echo
    double re = cos(ph), im = sin(ph);
    if (harsh && harsh != 2) { re += 0.4 * cos(hist[echo] + 1.0); im += 0.4 * sin(hist[echo] + 1.0); }
    buf[bi++] = std::clamp((int)lrint(127.4 + 100 * (re + nd(rng))), 0, 255);
    buf[bi++] = std::clamp((int)lrint(127.4 + 100 * (im + nd(rng))), 0, 255);
    if (bi == buf.size() || i == n - 1) {
      static bool gapDone = false;
      if (gap && t > 3.0 && !gapDone) {
        gapDone = true;
        if (2 * gap < bi) rx.onSamples(buf.data() + 2 * gap, bi - 2 * gap);
        g3 = rx.rdsInfo().groups;
      } else {
        rx.onSamples(buf.data(), bi);
      }
      bi = 0;
      auto q = rx.rdsInfo();
      if (tPi < 0 && q.pi >= 0) tPi = t - t0;
      if (t > t0 + 10 && !q.ps.empty() && (shown.empty() || shown.back() != q.ps)) shown.push_back(q.ps);
      if (g4 < 0 && gap && t > 4.0) g4 = q.groups;
    }
  }
  auto inf = rx.rdsInfo();
  printf("sync=%d quality=%.2f groups=%ld/%d PI=%04X PTY=%d TP=%d stereo=%d PS=\"%s\" RT=\"%s\" CT=\"%s\" AF=%d\n",
         inf.synced, inf.quality, inf.groups, (int)((secs - t0) * rb / 104), inf.pi, inf.pty, inf.tp, inf.stereoFlag,
         inf.ps.c_str(), inf.rt.c_str(), inf.ct.c_str(), inf.afCount);
  printf("PI nach %.2f s", tPi);
  if (gap) printf(", nach Lücke %ld Gruppen in 1 s (gesendet ~11)", g4 - g3);
  printf("\n");
  // clean signal: PI within 0.8 s (a false lock right after tuning used to cost 1.1 s more);
  // after a gap at least 7 of the 11 groups of the next second
  bool fast = tPi >= 0 && tPi < (sigma < 0.1 && !harsh ? 0.8 : 2.0) && (!gap || g4 - g3 >= 7);
  if (dynps) {
    bool mixed = false;
    printf("PS gezeigt:");
    for (auto& x : shown) { printf(" \"%s\"", x.c_str()); mixed |= x != "Radio Wü" && x != "LUCKY"; }
    printf("\n");
    bool ok = fast && !mixed && shown.size() >= 3;  // both names, at least one change back
    printf("RESULT %s\n", ok ? "OK" : "FEHLER");
    return ok ? 0 : 1;
  }
  bool ok = fast && inf.pi == PI && inf.ps == "Radio Wü" && inf.rt == "Spectra RDS-Test: Grüße aus Köln" && inf.pty == PTY &&
            inf.ct == "2026-11-20 14:05 +01:00";
  printf("RESULT %s\n", ok ? "OK" : "FEHLER");
  return ok ? 0 : 1;
}
