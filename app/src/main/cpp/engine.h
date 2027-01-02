// SPDX-License-Identifier: GPL-2.0-or-later
// The Engine owns the stick and routes its samples. The stick is either on the phone's USB port
// (librtlsdr) or on another computer that serves it with rtl_tcp (see sdr_device.h). A reader
// thread copies every buffer into a ring; a processing thread feeds the spectrum and the receiver of the
// current mode (analog radio, DAB, AIS, ACARS or the raw FIFO for external decoders).
// One instance, reached through Engine::get(); the JNI layer in jni.cpp is its only user.
#pragma once
#include "acars_rx.h"
#include "ais_rx.h"
#include "analog_rx.h"
#include "audio_out.h"
#include "dab_rx.h"
#include "dect.h"
#include "dvbs_rx.h"
#include "dvbt_rx.h"
#include "dvbt2_rx.h"
#include "fifo_writer.h"
#include "iridium.h"
#include "atv_rx.h"
#include "recorder.h"
#include "sdr_device.h"
#include "search_spectrum.h"
#include "spectrum.h"
#include "spur_cal.h"
#include "spur_filter.h"
#include "ts_player.h"
#include "tuner_filter.h"
#include "lora.h"
#include "wmbus.h"
#include <memory>
#include <mutex>
#include <string>
#include <thread>

// Analog also serves the pager decoder (NFM + PCM tap); Ism and Adsb stream raw samples into a FIFO
// Cal: the factory calibration (spur_cal.h): 1.92 MS/s into FactoryCal, no receiver
// Wmbus: the Wireless M-Bus recogniser (wmbus.h), 1.2 MS/s
// Iridium: the Iridium burst recogniser (iridium.h), 2.4 MS/s around 1625.5 MHz
// Lora: LoRa packets on several radio settings at once (lora.h), 2.0 MS/s
// Dect: the DECT band occupancy (dect.h), 3.456 MS/s, energy only, HackRF/rad1o only; no raw recording
// Tv: analogue television (atv_rx.h), 16 MS/s with a HackRF, 2.4 MS/s (AM only) with an RTL stick
// Dvbs: digital television over DVB-S/S2 (dvbs_rx.h), rate by symbol rate: 2.4 MS/s up to the stick's highest
// Dvbt: digital television over DVB-T (dvbt_rx.h), rate by channel width: 2.4 MS/s up to 10 MS/s with a HackRF
// Dvbt2: digital television over DVB-T2 (dvbt2_rx.h), rate by channel width as with Dvbt
enum class Mode : int { Idle = 0, Analog = 1, Dab = 2, Ism = 3, Adsb = 4, Ais = 5, Acars = 6, Cal = 7, Wmbus = 8, Iridium = 9, Dect = 10, Lora = 11, Tv = 12, Dvbs = 13, Dvbt = 14, Dvbt2 = 15 };

// Singleton. Public methods are thread-safe: they lock mtx_ or only read atomics.
class Engine {
public:
    static Engine& get();

    int open(int fd);  // USB: returns tuner type (>0) or negative error
    // A HackRF One or rad1o on the USB port (hackrf_sdr.h), receive only: 0 or a negative error.
    int openHackRf(int fd);
    // Network: connects to an rtl_tcp server (blocks up to timeoutMs, call off the UI thread).
    // Returns tuner type (>= 0) or -1 no connection, -2 not an rtl_tcp server, -3 server busy.
    int openTcp(const std::string& host, int port, int timeoutMs);
    // Plays a raw recording instead of a stick (see FileSdr). Returns 0 or a negative error.
    int openFile(const std::string& path, uint32_t rate, int64_t centerHz);
    float playbackProgress();
    // Recordings: WAV of what is heard / raw cu8 samples. Empty path stops. False = not started.
    bool recordAudio(const std::string& path);
    bool recordIq(const std::string& path);
    WavRecorder audioRec;
    FileRecorder iqRec;
    void close();
    // The getters below take mtx_: close() destroys dev_ under it while the poll loop asks.
    bool isNetwork() const { std::lock_guard<std::recursive_timed_mutex> l(mtx_); return dev_ && dev_->isNetwork(); }
    // Bytes received from the rtl_tcp server so far (0 for USB).
    uint64_t netBytes() const { std::lock_guard<std::recursive_timed_mutex> l(mtx_); return dev_ ? dev_->bytesReceived() : 0; }
    bool isOpen() const { std::lock_guard<std::recursive_timed_mutex> l(mtx_); return dev_ != nullptr; }
    std::string info();
    std::vector<int> gains();

    void setGain(int tenthDb);  // kGainAuto (-1) = the tuner's AGC, every other value a fixed gain (negative steps too)
    void setPpm(int ppm);
    void setBiasTee(bool on);
    void setDirectSampling(bool on);

    // Tuner IF filter (tuner_filter.h): [on] = as narrow as the running function needs, off =
    // automatic (as wide as the sample rate). It follows the function only, never the display.
    void setTunerFilter(bool on);
    // The whole band is needed (scanner and searches measure across it): automatic width, set
    // before this returns. The raw recording does the same by itself (recordIq).
    void setTunerFilterWhole(bool whole);
    // After a new demodulator width or ACARS channel list: the filter follows the new need.
    void refreshTunerFilter();
    // Tests only: holds mtx_ (another thread) as a hung stick's close() does.
    std::unique_lock<std::recursive_timed_mutex> lockForTest() { return std::unique_lock<std::recursive_timed_mutex>(mtx_); }
    // out[0]: 1 narrowed, 0 automatic, -1 tuner without filter control, -2 rtl_tcp, -3 direct
    // sampling, -4 playback, -5 no stick, -6 the last write failed (width unknown);
    // out[1]: width of the filter now (Hz, 0 = unknown).
    // [state, width Hz, lowest stick centre Hz, lowest analog station Hz] (the last two 0: no limit, see tunerLowest())
    void tunerFilter(int out[4]) const { out[0] = tfState_.load(); out[1] = tfWidth_.load(); out[2] = tfLowest_.load(); out[3] = tfLowestStation_.load(); }

    // Switches the receiver: stops the stream, sets sample rate / buffer size for the mode and
    // restarts. Idle stops streaming entirely.
    void setMode(Mode m);
    // Analog mode with the reduced input (AnalogRx::kNarrowRate) for one narrow channel. With
    // [restart] a running analog stream is switched at once, otherwise it applies to the next
    // setMode().
    void setAnalogNarrow(bool on, bool restart);
    Mode mode() const { return mode_; }

    // analog: picks the stick centre frequency itself and returns it
    int64_t analogTune(int64_t hz);
    // The station tuned before moved to [hz] (Doppler shift): its decoders go on. Tunes afresh, as
    // analogTune() does, when the stick has to be retuned for it. Returns the stick centre.
    int64_t analogFollow(int64_t hz);
    // Tunes the stick directly (all modes except Analog, which uses analogTune()).
    void setHwFrequency(int64_t hz);
    int64_t centerFrequency() const { return center_; }

    // Factory calibration (Mode::Cal): tunes the stick to hz and has cal take the window there
    // after the settling. false: not in Mode::Cal or no stick.
    bool calTune(int64_t hz);
    FactoryCal cal;
    // The table of the factory calibration for placing the stick centre (analogTune): fixed lines
    // (absolute Hz, height above the noise in dB) are kept outside the tuner's IF filter where a
    // choice of the centre allows it, lines that move with the tuning (Hz from the stick centre)
    // out of the wanted channel. Empty: the centre is placed as without a calibration.
    void setFactoryTable(std::vector<std::pair<double, float>> fixed, std::vector<double> tuning);
    uint32_t sampleRate() const { return rate_; }

    AudioOut audio;
    AnalogRx analog{audio};
    SpurDetector spurs;
    // notches removing a line right now: marked lines in the analog channel, or lines in the band
    // (the other modes)
    int spursActive() const { return mode_.load() == Mode::Analog ? analog.spursActive() : wideActive_.load(); }
    // The "Störung" button: marks the strongest narrow line around hz (+-searchHz). In analog mode it
    // searches the receive channel itself (its real passband). In the modes with a carrier it never
    // takes the line at the tuned frequency (ChannelBand::guard) nor the strongest line in the
    // channel, wherever it lies: that is most likely the station, SpurMark::AtCarrier.
    SpurMark markSpur(double hz, double searchHz);
    // Pager wideband: the further channels (absolute Hz) with one FIFO each, empty lists stop them
    // (MultiNfm::set); the tuner filter is set to cover them.
    void setPagerChannels(const std::vector<int64_t>& hz, const std::vector<std::string>& fifos);
    DabRx dab{audio};
    AisRx ais;
    AcarsRx acars;
    WmbusRx wmbus;
    IridiumRx iridium;
    DectRx dect;
    LoraRx lora;
    AtvRx tv;
    // Television: FM or AM, before setMode(Mode::Tv) and while it runs (it starts anew then).
    void setTv(bool fm);
    DvbsRx dvbs;
    dvb::DvbtRx dvbt;
    dvb::DvbT2Rx dvbt2;
    // Digital television: input rate, symbol rate (0: automatic), where the signal lies from the stick's centre and
    // how far around that it is searched; a running receiver starts anew.
    void setDvbs(int rate, int symbolRate, int offsetHz, int rangeHz);
    void setDvbt(int rate, int widthHz, int offsetHz, bool lowPriority);
    void setDvbt2(int rate, int widthHz, int offsetHz, int plp);  // plp: number of the stream, -1: the first
    TsPlayer ts;  // picture and sound of the receivers that give a transport stream
    RawFifoSink raw;  // rtl_433 (Ism) and dump1090 (Adsb)
    Spectrum spectrum;
    // the signal searches' spectrum: computed only during a dwell a search asked for
    SearchSpectrum searchSpectrum;
    std::atomic<bool> streamError{false};
    // ms since the stick delivered the last buffer, -1 when not streaming (stall watchdog)
    int msSinceData() const;
    // bytes dropped because processing could not keep up (USB reading never waits for DSP)
    uint64_t overruns() const { return overrun_.load(); }
    // Input level of the samples since the last call, for the app's own gain control:
    // out[0] share of samples at the ADC's ends (0 or 255: clipped), out[1] RMS in dBFS
    // (full scale = 1, i.e. |I + jQ| of 127.5), out[2] number of samples. Resets the counts.
    void takeLevel(double out[3]);
    bool isLost() const { std::lock_guard<std::recursive_timed_mutex> l(mtx_); return dev_ && (lost_.load() || !dev_->alive()); }

private:
    // Half width (Hz, around the stick centre) the current mode's receiver needs (caller holds mtx_).
    double usedHalfSpan();
    // Sets the tuner filter for the current mode and view, touching the stick only on a change
    // (caller holds mtx_).
    // [follow]: the analog station moved by the NCO alone (no retune of the stick): never narrowed
    // then, widened once to the whole NCO window when it is no longer covered.
    void updateTunerFilter(bool follow = false);
    // half the band (Hz from the stick centre) analogTune() lets the NCO use
    double analogWindowHalf() const;
    // After a retune or a filter width change: the spectrum (tagged [hz]) and the gain control's
    // level skip what was taken before it and during the settling (bytesBeforeChange()). Caller
    // holds mtx_.
    void flushSettling(int64_t hz);
    // samples (not bytes) to skip after a change of frequency or filter width
    size_t settlingSkip();
    bool tvFm_ = true;
    int dvbsIn_ = 2400000, dvbsRate_ = 0, dvbsOffset_ = 0, dvbsRange_ = 100000;
    int dvbtIn_ = 2400000, dvbtWidth_ = 2000000, dvbtOffset_ = 0;
    int dvbt2In_ = 2400000, dvbt2Width_ = 1700000, dvbt2Offset_ = 0;
    bool tfOn_ = true;
    bool whole_ = false;      // scanner or search running
    int tfUsedHalf_ = -1;     // the receiver's used half width when the width was last set
    std::atomic<bool> rawRec_{false};  // raw recording running (set also without mtx_, see recordIq)
    bool tfFailed_ = false;   // the last write failed: back off, width unknown
    uint32_t tfFailReq_ = 0;
    int64_t tfFailMs_ = 0;
    std::atomic<bool> tfPending_{false};  // recordIq() changed the need without the lock
    std::atomic<int64_t> recSkip_{0};  // bytes the raw recording skips after the filter changed
    uint32_t tfSent_ = 0;    // request in force on the stick
    bool tfForce_ = true;    // the stick's filter is unknown (new stick, tuner set up anew)
    std::atomic<int> tfState_{-5}, tfWidth_{0}, tfLowest_{0}, tfLowestStation_{0};
    // Lowest stick centre the tuner receives at (0 = no limit). Caller holds mtx_.
    int64_t tunerLowest();
    bool upconverts_ = false;  // the stick is an RTL-SDR Blog V4 (attach): no lowest centre
    SpurCanceller wideSpur_;  // processing thread only
    // the part of the band each wideband mode's decoder uses, relative to the stick centre
    std::vector<std::pair<double, double>> occupied(Mode m, int64_t center);
    std::atomic<int> wideActive_{0};
    // input level (processing thread adds, takeLevel() takes)
    std::atomic<uint64_t> lvlClip_{0}, lvlN_{0};
    std::atomic<double> lvlSq_{0};
    // clipped and all ADC values of a device that decimates itself (SdrDevice::setLevelTap)
    std::atomic<uint64_t> lvlAdcClip_{0}, lvlAdcN_{0};
    // bytes still to pass unmeasured after a change of gain, frequency or filter width (processing thread counts down),
    // and (rtl_tcp) a time before which nothing is measured
    std::atomic<int64_t> lvlSkip_{0};
    std::atomic<int64_t> lvlSkipUntil_{0};
    static constexpr int kGainAuto = -1;            // setGain: the tuner's AGC
    static constexpr int64_t kNetLevelSkipMs = 400; // rtl_tcp: no level measured this long after a change
    // Samples still to come from before a change of frequency, gain or filter width, in bytes: what
    // waits in the ring and (network) in the socket, plus the tuner's settling (40 ms) or the
    // server's own queue (100 ms), at most 2 s. The one estimate for the spectrum and the level.
    // Caller holds mtx_, device usable.
    size_t bytesBeforeChange();
    // Starts the level measurement anew after [skipBytes] (and, on rtl_tcp, kNetLevelSkipMs). Every
    // change of the front end calls it: setGain() directly, a retune or a tuner filter width
    // through flushSettling(). Caller holds mtx_.
    void restartLevel(size_t skipBytes);
    // Installs an opened device (caller holds mtx_).
    int attach(std::unique_ptr<SdrDevice> d);
    // Starts the USB read thread and the processing thread.
    void startStream();
    void stopStream();
    // Processing thread: takes buffers from ring_ and passes them to spectrum + active sink.
    void processLoop();
    bool usable() const { return dev_ && !lost_.load() && dev_->alive(); }
    void applyFrequency(int64_t hz);
    // Sample callback on the USB/network thread: only copies into ring_ (counts overruns when full).
    // ctx is the ReaderCtx of the stream.
    static void rtlCallback(unsigned char* buf, uint32_t len, void* ctx);
    // One per reader thread. A reader that does not leave a hung stick is abandoned: from then on
    // its callbacks and its exit touch nothing of the Engine, and its device is never destroyed.
    struct ReaderCtx {
        Engine* engine;
        std::atomic<bool> abandoned{false};
    };
    std::shared_ptr<ReaderCtx> reader_;
    std::vector<std::unique_ptr<SdrDevice>> abandonedDevs_;  // still used by an abandoned reader

    mutable std::recursive_timed_mutex mtx_;
    std::unique_ptr<SdrDevice> dev_;
    std::thread thread_;
    std::atomic<SampleSink*> sink_{nullptr};
    std::atomic<int64_t> lastDataMs_{0};
    std::atomic<bool> streaming_{false};
    std::atomic<bool> readerDone_{true};  // reader thread has left readAsync()
    // stick stopped answering: no more control transfers (each would block ~300 ms per register)
    mutable std::atomic<bool> lost_{false};

    // USB thread -> ring -> processing thread
    std::vector<uint8_t> ring_;
    std::atomic<size_t> rHead_{0}, rTail_{0};
    std::atomic<bool> procRun_{false};
    std::thread procThread_;
    std::atomic<uint64_t> overrun_{0};
    // read without mtx_ by mode(), centerFrequency(), sampleRate() (poll loop, recorder)
    std::atomic<Mode> mode_{Mode::Idle};
    std::atomic<Mode> modeTarget_{Mode::Idle};  // the mode the last setMode() or close() goes to (set before the lock)
    std::atomic<int64_t> center_{100000000};
    int64_t analogTuned_ = 0;
    std::vector<std::pair<double, float>> calFixed_;  // under mtx_, see setFactoryTable()
    std::vector<double> calTuning_;                   // under mtx_
    // the stick centre for a station at hz among the offsets the receiver allows, by the factory
    // table (caller holds mtx_): shift = the offset used without a table, the others keep
    // minOff < |offset| < maxOff like the window analogTune() keeps the station in
    int64_t calCentre(int64_t hz, int64_t shift, int64_t minOff, int64_t maxOff);
    // a line of the factory table that moves with the tuning lies in the channel at offset off
    bool calTuningHit(int64_t off);
    // the next analogTune() must tune the stick even if the station lies inside the offset window of
    // the old centre: set by setMode() and attach(). (A centre of 0 cannot mean "untuned": a station
    // between 150 and 668 kHz is inside the window of that centre too.)
    bool retune_ = true;
    std::atomic<uint32_t> rate_{1920000};
    bool analogNarrow_ = false;
    uint32_t bufLen_ = 65536;
    bool directSampling_ = false;
    int dsActive_ = -1;
};
