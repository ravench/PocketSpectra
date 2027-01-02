// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// FreeDV, the digital voice of radio amateurs on shortwave: the modes 1600, 700C, 700D and 700E with
// the modems and the speech codec of codec2 (third_party/codec2, LGPL-2.1), and RADE V1 and V2, whose
// receivers are neural networks with the FARGAN vocoder (third_party/rade, BSD). Input is the audio of
// the SSB receiver, output speech at 8 kHz, of RADE at 16 kHz.
//
// All candidate modes listen side by side, as nothing in a FreeDV signal is common to them. A mode
// wins once its modem has kept synchronisation for kWin; the others then pause until it has been
// without for kHold. No speech is given out before a mode has won.
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

struct freedv;

class FreedvReceiver {
public:
    enum Mode { M1600, M700C, M700D, M700E, RadeV1, RadeV2, kModes };
    static constexpr int kRate = 8000;
    FreedvReceiver();
    ~FreedvReceiver();
    FreedvReceiver(const FreedvReceiver&) = delete;
    FreedvReceiver& operator=(const FreedvReceiver&) = delete;
    // mask: bit k = Mode k is a candidate; starts afresh
    void start(unsigned mask);
    // another frequency: let go of the mode at once, all listen again (cheap, unlike start())
    void retuned();
    // audio at 48 kHz, any level up to about +-1; speech (16-bit scale) is appended to out: 8 kHz, 16 kHz
    // while wide() (it changes only while no mode is held; out must be empty or of the same rate then)
    void feed(const float* x, size_t n, std::vector<int16_t>& out);
    bool wide() const { return wide_; }
    struct State {
        int mode = -1;        // the mode that won, -1: none
        float snrDb = 0;      // in 3 kHz, the modem's own estimate
        std::string text;     // what the station sends beside its speech (callsign, locator)
    };
    State state() const;

private:
    struct Rx;
    static void textRx(void* self, char c);
    std::vector<std::unique_ptr<Rx>> rx_;
    std::vector<float> fir_, hist_;
    size_t pos_ = 0;
    int phase_ = 0, won_ = -1;
    long long now_ = 0, lost_ = 0;
    bool wide_ = false;
    float level_ = 0;  // power of the audio, about 0.5 s back
    mutable std::mutex mtx_;
    State st_;
};
