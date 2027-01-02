// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "dsp.h"
#include <cstdint>
#include <functional>
#include <map>
#include <string>
#include <vector>

// FST4 and FST4W: slow modes of WSJT-X for the long and medium waves. Transmissions of 15 s to half an hour that
// start one second (15 s slots: half a second) into the slot; 160 symbols of 4-GFSK, their spacing equal to the
// keying rate, in five groups of eight sync symbols with 120 of data between them. FST4 carries the 77 bit messages
// of FT8 in a (240,101) LDPC code, FST4W a beacon message like WSPR (callsign, locator, power: 50 bits) in a
// (240,74) one; both have a CRC of 24 bits.
// The receiver follows the decoder of WSJT-X 2.7 (lib/fst4_decode.f90, lib/fst4/*.f90, (C) Joe Taylor K1JT,
// Steve Franke K9AN and others, GPL-3.0-or-later), written anew in C++ with a narrower input: a slot of half an
// hour is kept and transformed at 1500 samples/s (FST4W: 375) and not at 12 kHz.
namespace fst4 {

typedef std::complex<float> cf;
constexpr int kSymbols = 160;

struct Period {
    int seconds, nsps, ndown, nfft2;  // samples per symbol at 12 kHz, down to the rate of one signal, samples of the slot there
};
// The timing of [seconds]; null: no such period (FST4W starts at 120 s).
const Period* period(int seconds, bool w);

// 12 kHz audio -> complex baseband of the searched part of the band.
class Front {
public:
    void init(int seconds, bool w);
    size_t process(const float* in, size_t n, cf* out);  // out: room for n / decim() + 1
    int decim() const { return decim_; }
    int rate() const { return 12000 / decim_; }
    double centre() const { return centre_; }
    double halfWidth() const { return half_; }  // Hz to both sides that are searched
    double delay() const { return delay_; }     // s
private:
    int decim_ = 4;
    double centre_ = 1600, half_ = 1400, delay_ = 0;
    dsp::DecimatorC dec_;
    std::vector<cf> osc_, tmp_;
    size_t at_ = 0;
};

struct Decode {
    float snr;   // dB in 2500 Hz
    float dt;    // s against the nominal start
    float freq;  // Hz, lowest tone above the dial frequency
    std::string text;
};

// Bits of a decoded word, first bit in bit 7 of byte 0, to the text of its message: 77 of FST4 (as FT8), 50 of FST4W.
// False: nothing a station sends.
typedef std::function<bool(const uint8_t* bits, std::string& text)> Unpack;

// Decodes one slot of front.rate() samples/s, I and Q in turn; [slot] is emptied (its memory is needed). [heard]: FST4W stations
// ("CALL GRID") decoded before; one of them is also taken from a word too weak for its CRC.
std::vector<Decode> decode(std::vector<float>& slot, const Front& front, int seconds, bool w, const Unpack& unpack, std::vector<std::string>& heard);

// The 50 bits of FST4W: "CALL GRID dBm", "PFX/CALL dBm" or "<CALL> GRID6". [calls]: callsigns by their hash of 22 bits.
bool unpackW(const uint8_t* bits, std::string& text, std::map<uint32_t, std::string>& calls);
uint32_t hash22(const std::string& call);

// For the tests: the 160 tones of a message ([bits]: 77 or 50, one per byte).
void encode(const uint8_t* bits, bool w, uint8_t tones[kSymbols]);

}  // namespace fst4
