// SPDX-License-Identifier: GPL-2.0-or-later
// JNI bridge: every external function of app.pocketspectra.sdr.NativeSdr (Kotlin) maps to one
// function here. Data structures are flattened into byte records or delimited strings so the
// Kotlin side can parse them without JNI object handling.
#include <cstring>
#include <csignal>
#include <jni.h>
#include <mutex>
#include <string>
#include <thread>
#include <unistd.h>
#include <cerrno>
#include <sys/ioctl.h>
#include <linux/usbdevice_fs.h>
#include "engine.h"
#include "ft8_rx.h"
#include "packet.h"
#include "bpsk.h"
#include "dstar.h"
#include "dmr_voice.h"
#include "p25_voice.h"
#include "p25p2_voice.h"
#include "tetra_voice.h"
#include "ysf.h"
#include "m17.h"
#include "m17_voice.h"
#include "freedv_rx.h"
#include "tetra.h"
#include "tetrapol.h"
#include "p25.h"
#include "voice_auto.h"
#include "mpt1327.h"
#include "hdlc4800.h"
#include "wmbus.h"
#include "lora.h"
#include "iridium.h"
#include "dect.h"
#include <algorithm>

// librtlsdr and libusb report USB problems ("cb transfer status", "PLL not locked", ...) on
// stderr, which Android discards. Redirect it into the log.
// On Linux stderr already reaches the terminal (and the log shim writes there itself).
static void captureStderr() {
#ifdef __ANDROID__
    static bool done = false;
    if (done) return;
    int p[2];
    if (pipe(p) != 0) return;
    setvbuf(stderr, nullptr, _IONBF, 0);
    dup2(p[1], STDERR_FILENO);
    close(p[1]);
    done = true;
    std::thread([fd = p[0]]() {
        std::string cur;
        char buf[512];
        ssize_t n;
        while ((n = read(fd, buf, sizeof buf)) > 0) {
            for (ssize_t i = 0; i < n; i++) {
                if (buf[i] == '\n' || cur.size() > 400) {
                    if (!cur.empty()) {
                        __android_log_write(ANDROID_LOG_WARN, "librtlsdr", cur.c_str());
                        rslog::line(ANDROID_LOG_WARN, "librtlsdr", cur.c_str());
                    }
                    cur.clear();
                } else {
                    cur += buf[i];
                }
            }
        }
    }).detach();
#endif
}

// Builds the JNI symbol name: Java_<package>_<class>_<method>.
#define FN(name) Java_app_pocketspectra_sdr_NativeSdr_##name

namespace {
// A Java string from bytes that came over the air or from a file name. NewStringUTF wants
// modified UTF-8 and aborts the app on anything else, so invalid sequences, NUL and 4-byte
// characters (emojis) become '?'.
jstring javaString(JNIEnv* env, const std::string& in) {
    std::string s;
    s.reserve(in.size());
    const auto* b = reinterpret_cast<const unsigned char*>(in.data());
    size_t n = in.size();
    for (size_t i = 0; i < n;) {
        unsigned c = b[i];
        size_t len = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : 0;
        bool ok = c != 0 && len > 0 && i + len <= n;
        for (size_t k = 1; ok && k < len; k++) ok = (b[i + k] & 0xC0) == 0x80;
        if (ok && len == 2) ok = c >= 0xC2;                                          // no overlong
        if (ok && len == 3) ok = !(c == 0xE0 && b[i + 1] < 0xA0) && !(c == 0xED && b[i + 1] >= 0xA0);  // no overlong, no surrogates
        if (ok) { s.append(in, i, len); i += len; }
        else { s += '?'; i++; }
    }
    return env->NewStringUTF(s.c_str());
}
// A field of a record the Kotlin side splits at the given separators: they become spaces.
std::string field(const std::string& in, const char* seps) {
    std::string s = in;
    for (auto& c : s)
        if ((unsigned char)c < 0x20 || std::strchr(seps, c)) c = ' ';
    return s;
}
}  // namespace
static Engine& E() { return Engine::get(); }
// below (inside extern "C"), with the voice decoders kept in this file
extern "C" { static void voiceRetuned(int64_t hz); }
// A reset of one of them (switched on, from the UI thread) against the retune notice (under the
// receiver's lock, which the reset does not hold)
static std::mutex voiceRetuneMtx;

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM*, void*) {
    signal(SIGPIPE, SIG_IGN);  // writing to a closed rtl_433 pipe must not kill the app
    E().analog.setRetuneSink(voiceRetuned);
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL FN(setLogFile)(JNIEnv* env, jobject, jstring path) {
    if (!path) return;
    const char* p = env->GetStringUTFChars(path, nullptr);
    if (!p) return;
    rslog::setFile(p);
    env->ReleaseStringUTFChars(path, p);
    captureStderr();
}

JNIEXPORT jint JNICALL FN(open)(JNIEnv*, jobject, jint fd) { return E().open(fd); }
// HackRF One or rad1o, receive only (hackrf_sdr.h): 0 or a negative error
JNIEXPORT jint JNICALL FN(openHackRf)(JNIEnv*, jobject, jint fd) { return E().openHackRf(fd); }
JNIEXPORT jint JNICALL FN(openTcp)(JNIEnv* env, jobject, jstring host, jint port, jint timeoutMs) {
    if (!host) return -1;
    const char* h = env->GetStringUTFChars(host, nullptr);
    if (!h) return -1;
    std::string hs(h);
    env->ReleaseStringUTFChars(host, h);
    return E().openTcp(hs, port, timeoutMs);
}
JNIEXPORT void JNICALL FN(close)(JNIEnv*, jobject) { E().close(); }

static std::string jstr(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* c = env->GetStringUTFChars(s, nullptr);
    if (!c) return "";  // out of memory: exception pending in Java
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}
JNIEXPORT jint JNICALL FN(openFile)(JNIEnv* env, jobject, jstring path, jint rate, jlong center) {
    return E().openFile(jstr(env, path), (uint32_t)rate, center);
}
JNIEXPORT jfloat JNICALL FN(playbackProgress)(JNIEnv*, jobject) { return E().playbackProgress(); }
JNIEXPORT jboolean JNICALL FN(recordAudio)(JNIEnv* env, jobject, jstring path) { return E().recordAudio(jstr(env, path)); }
JNIEXPORT jboolean JNICALL FN(recordIq)(JNIEnv* env, jobject, jstring path) { return E().recordIq(jstr(env, path)); }
/** [audio bytes, raw bytes, dropped bytes] of the running recordings */
JNIEXPORT jlongArray JNICALL FN(recordBytes)(JNIEnv* env, jobject) {
    jlong v[3] = {(jlong)E().audioRec.bytes(), (jlong)E().iqRec.bytes(), (jlong)(E().audioRec.dropped() + E().iqRec.dropped())};
    jlongArray a = env->NewLongArray(3);
    if (!a) return nullptr;  // out of memory: exception pending in Java
    env->SetLongArrayRegion(a, 0, 3, v);
    return a;
}
JNIEXPORT jlong JNICALL FN(netBytes)(JNIEnv*, jobject) { return (jlong)E().netBytes(); }
JNIEXPORT jboolean JNICALL FN(isStreamError)(JNIEnv*, jobject) { return E().streamError.load(); }
JNIEXPORT jint JNICALL FN(msSinceData)(JNIEnv*, jobject) { return E().msSinceData(); }
// USB port reset of a stick that stopped delivering (USBDEVFS_RESET on its usbfs descriptor, as
// rtl-tcp-android's recovery and the host's stick_reset do): the device keeps its address, its
// interfaces are bound again. 0 = done, otherwise -errno. The engine must be closed.
JNIEXPORT jint JNICALL FN(usbReset)(JNIEnv*, jobject, jint fd) {
    if (fd < 0) return -EBADF;
    return ioctl(fd, USBDEVFS_RESET, 0) == 0 ? 0 : -errno;
}
JNIEXPORT jboolean JNICALL FN(isLost)(JNIEnv*, jobject) { return E().isLost(); }
JNIEXPORT jlong JNICALL FN(overruns)(JNIEnv*, jobject) { return (jlong)E().overruns(); }

JNIEXPORT jdoubleArray JNICALL FN(takeLevel)(JNIEnv* env, jobject) {
    double v[3];
    E().takeLevel(v);
    jdoubleArray a = env->NewDoubleArray(3);
    if (a) env->SetDoubleArrayRegion(a, 0, 3, v);
    return a;
}

JNIEXPORT jstring JNICALL FN(info)(JNIEnv* env, jobject) { return javaString(env, E().info()); }

JNIEXPORT jintArray JNICALL FN(gains)(JNIEnv* env, jobject) {
    auto g = E().gains();
    jintArray a = env->NewIntArray((jsize)g.size());
    if (!a) return nullptr;  // out of memory: exception pending in Java
    env->SetIntArrayRegion(a, 0, (jsize)g.size(), g.data());
    return a;
}

JNIEXPORT void JNICALL FN(setGain)(JNIEnv*, jobject, jint g) { E().setGain(g); }
JNIEXPORT void JNICALL FN(setPpm)(JNIEnv*, jobject, jint p) { E().setPpm(p); }
JNIEXPORT void JNICALL FN(setAfc)(JNIEnv*, jobject, jboolean on) { E().analog.setAfc(on); }
JNIEXPORT jfloat JNICALL FN(afcHz)(JNIEnv*, jobject) { return E().analog.afcHz(); }
JNIEXPORT void JNICALL FN(setSondeDecoder)(JNIEnv*, jobject, jboolean on) { E().analog.setSondeDecoder(on); E().refreshTunerFilter(); }
/** Sonde frames of all types since the last call, one per line:
 *  type|serial|frame|lat|lon|alt|vE|vN|vU|sats|battery|hasPos; sats and battery empty = not sent */
JNIEXPORT jstring JNICALL FN(sondePoll)(JNIEnv* env, jobject) {
    std::string s;
    char line[320], sats[16], batt[16];
    for (auto& f : E().analog.sondePoll()) {
        sats[0] = batt[0] = 0;
        if (f.sats >= 0) snprintf(sats, sizeof sats, "%d", f.sats);
        if (f.batteryV > 0) snprintf(batt, sizeof batt, "%.1f", f.batteryV);
        snprintf(line, sizeof line, "%s|%s|%d|%.6f|%.6f|%.1f|%.2f|%.2f|%.2f|%s|%s|%d\n", field(f.type, "|").c_str(), field(f.serial, "|").c_str(),
                 f.frame, f.lat, f.lon, f.alt, f.vE, f.vN, f.vU, sats, batt, f.hasPos ? 1 : 0);
        s += line;
    }
    return javaString(env, s);
}
JNIEXPORT jlong JNICALL FN(sondeSyncs)(JNIEnv*, jobject) { return E().analog.sondeSyncs(); }
/** frame starts per sonde type: RS41, DFM, M10, M20 */
JNIEXPORT jlongArray JNICALL FN(sondeSyncCounts)(JNIEnv* env, jobject) {
    long n[AnalogRx::kSondeTypes];
    E().analog.sondeSyncs(n);
    jlong v[AnalogRx::kSondeTypes];
    for (int i = 0; i < AnalogRx::kSondeTypes; i++) v[i] = n[i];
    jlongArray a = env->NewLongArray(AnalogRx::kSondeTypes);
    if (a) env->SetLongArrayRegion(a, 0, AnalogRx::kSondeTypes, v);
    return a;
}
JNIEXPORT void JNICALL FN(setCwDecoder)(JNIEnv*, jobject, jboolean on) { E().analog.setCwDecoder(on); }
JNIEXPORT jstring JNICALL FN(cwPoll)(JNIEnv* env, jobject) { return javaString(env, E().analog.cw.poll()); }
JNIEXPORT jint JNICALL FN(cwWpm)(JNIEnv*, jobject) { return E().analog.cw.wpm(); }
// 9600 Bd packet radio (G3RUH) on the NFM discriminator; kept here, fed through the receiver's sink
static PacketDecoder packetRx;
// FX.25 and IL2P beside the plain frames that multimon-ng (1200 Bd) and HfPacketDecoder (300 Bd) read
static AfskFecDecoder packetAfsk;
static HfFecDecoder packetHf;
/** 9600: all frames; 1200: those with FEC; 300: those with FEC, from packetBits(); 0: off. */
JNIEXPORT void JNICALL FN(setPacketDecoder)(JNIEnv*, jobject, jint baud) {
    E().analog.setDiscriminatorSink(nullptr);  // waits for a feed() in progress
    packetRx.reset();  // all of them: nothing of the speed before may come out at the new one
    packetAfsk.reset();
    packetHf.reset();
    if (baud == 9600) E().analog.setDiscriminatorSink([](const float* x, size_t n) { packetRx.feed(x, n); });
    else if (baud == 1200) E().analog.setDiscriminatorSink([](const float* x, size_t n) { packetAfsk.feed(x, n); });
}
/** The next bits (bytes 0 or 1) of one of HfPacketDecoder's receivers. */
JNIEXPORT void JNICALL FN(packetBits)(JNIEnv* env, jobject, jint branch, jbyteArray bits) {
    std::vector<uint8_t> b((size_t)env->GetArrayLength(bits));
    env->GetByteArrayRegion(bits, 0, (jsize)b.size(), (jbyte*)b.data());
    packetHf.bits(branch, b.data(), b.size());
}
/** AX.25 frames since the last call, one per line: hex digits (without the CRC), then for frames with
 *  FEC " F" (FX.25), " I" (IL2P) or " C" (IL2P with CRC) and the number of bytes corrected. */
JNIEXPORT jstring JNICALL FN(packetPoll)(JNIEnv* env, jobject) {
    std::string s;
    auto put = [&s](const std::vector<PacketFrame>& frames) {
        for (auto& f : frames) {
            for (uint8_t b : f.data) {
                s += "0123456789ABCDEF"[b >> 4];
                s += "0123456789ABCDEF"[b & 15];
            }
            if (f.kind != PacketFrame::Plain) s = s + ' ' + " FIC"[f.kind] + ' ' + std::to_string(f.fixed);
            s += '\n';
        }
    };
    put(packetRx.poll());
    put(packetAfsk.poll());
    put(packetHf.poll());
    return javaString(env, s);
}
// BPSK telemetry of satellites: decoder kept here, fed with the complex channel samples (AM filter)
static BpskDecoder bpskRx;
JNIEXPORT void JNICALL FN(setBpskDecoder)(JNIEnv*, jobject, jint baud) {  // 1200, 2400, 4800, 9600; 0 off
    E().analog.setIqSink(nullptr);  // waits for a feed() in progress
    if (baud <= 0) return;
    bpskRx.setBaud(baud);
    E().analog.setIqSink([](const std::complex<float>* x, size_t n) { bpskRx.feed(x, n); });
}
/** Frames since the last call, one per line: "F errors hex" (AO-40 FEC, 256 bytes) or "A 0 hex" (AX.25 without the CRC). */
JNIEXPORT jstring JNICALL FN(bpskPoll)(JNIEnv* env, jobject) {
    std::string s;
    for (auto& f : bpskRx.poll()) {
        s += (f.fec ? "F " : "A ") + std::to_string(f.errors) + " ";
        for (uint8_t b : f.data) {
            s += "0123456789ABCDEF"[b >> 4];
            s += "0123456789ABCDEF"[b & 15];
        }
        s += '\n';
    }
    return javaString(env, s);
}
/** quality 0..1, offset in the channel in Hz */
JNIEXPORT jfloatArray JNICALL FN(bpskState)(JNIEnv* env, jobject) {
    const jfloat v[2] = {bpskRx.quality(), bpskRx.offsetHz()};
    jfloatArray a = env->NewFloatArray(2);
    if (a) env->SetFloatArrayRegion(a, 0, 2, v);
    return a;
}
JNIEXPORT void JNICALL FN(setVdl2Decoder)(JNIEnv*, jobject, jboolean on) { E().analog.setVdl2Decoder(on); }
/** VDL2 messages, records separated by 0x1E, fields by 0x1F:
 *  src|srcType|dst|dstType|kind|acars(0/1)|reg|label|flight|text|level */
JNIEXPORT jbyteArray JNICALL FN(vdl2Poll)(JNIEnv* env, jobject) {
    std::string s;
    char num[64];
    for (auto& m : E().analog.vdl2.poll()) {
        snprintf(num, sizeof num, "%06X\x1f%d\x1f%06X\x1f%d\x1f%c\x1f%d\x1f", m.src, m.srcType, m.dst, m.dstType, m.kind, m.acars ? 1 : 0);
        s += num;
        const char* sep = "\x1e\x1f";
        s += field(m.reg, sep) + "\x1f" + field(m.label, sep) + "\x1f" + field(m.flight, sep) + "\x1f";
        for (char c : m.text) s += (c == 0x1e || c == 0x1f) ? ' ' : c;  // text keeps its line breaks
        s += "\x1f";
        snprintf(num, sizeof num, "%.1f\x1e", m.levelDb);
        s += num;
    }
    jbyteArray a = env->NewByteArray((jsize)s.size());
    if (!a) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(a, 0, (jsize)s.size(), reinterpret_cast<const jbyte*>(s.data()));
    return a;
}
JNIEXPORT void JNICALL FN(setDmrDecoder)(JNIEnv*, jobject, jboolean on) { E().analog.setDmrDecoder(on); }
JNIEXPORT void JNICALL FN(setDpmrDecoder)(JNIEnv*, jobject, jboolean on) { E().analog.setDpmrDecoder(on); }
// NXDN: baud 2400 (NXDN48), 4800 (NXDN96), 0 off
JNIEXPORT void JNICALL FN(setNxdnDecoder)(JNIEnv*, jobject, jint baud) { E().analog.setNxdnDecoder(baud); }
// D-STAR and System Fusion: callsigns, text, position and the voice. The decoders and their speech
// synthesis (mbelib) are kept here and fed through the receiver's signalling sink; the speech goes to
// the same output as DMR's (voicePcm, then level, 48 kHz and playout buffer).
static DstarDecoder dstarRx;
static YsfDecoder ysfRx;
static P25VoiceDecoder p25VoiceRx;
static P25Phase2Decoder p25p2Rx;  // beside phase 1 wherever that runs
static DmrVoice p25p2Voice[2];    // one speaker per time slot
static TetraVoice tetraVoiceRx;
static DmrVoice dvVoice;  // used only on the processing thread, inside the sink
// The automatic choice of the digital voice mode (voice_auto.h): all voice decoders side by side,
// and TETRA, Tetrapol and P25 recognised by their type
static VoiceAuto voiceAuto;
// D-STAR's and System Fusion's speech to the output; in the automatic choice only once that mode
// has won (VoiceAuto::speaks: the codec starts afresh then, as at the first frame of a call)
static void dstarSpeech(const char f[4][24], bool first) {
    if (!voiceAuto.speaks(VoiceAuto::Dstar, first)) return;
    if (first) dvVoice.reset();  // the codec state belongs to one speaker
    float pcm[160];
    dvVoice.dstar(f, pcm);
    E().analog.voicePcm(1, pcm);
}
static void ysfSpeech(const YsfDecoder::Voice& v) {
    bool first = v.first;
    if (!voiceAuto.speaks(VoiceAuto::Ysf, first)) return;
    if (first) dvVoice.reset();
    float pcm[160];
    if (v.codec == YsfDecoder::kAmbe) dvVoice.frame(v.ambe, pcm);
    else if (v.codec == YsfDecoder::kAmbeData) dvVoice.ambeData(v.data, v.repaired, pcm);
    else dvVoice.imbe(v.imbe, pcm);
    E().analog.voicePcm(1, pcm);
}
static void p25Speech(const char f[8][23], bool first) {
    if (!voiceAuto.speaks(VoiceAuto::P25Voice, first)) return;
    if (first) dvVoice.reset();
    float pcm[160];
    dvVoice.imbe(f, pcm);
    E().analog.voicePcm(1, pcm);
}
static void p25p2Speech(int slot, const char f[4][24], bool first) {
    bool fresh = false;  // another mode spoke last
    if (!voiceAuto.speaks(VoiceAuto::P25Voice, fresh)) return;
    if (fresh) for (DmrVoice& v : p25p2Voice) v.reset();
    else if (first) p25p2Voice[slot - 1].reset();
    float pcm[160];
    p25p2Voice[slot - 1].frame(f, pcm);
    E().analog.voicePcm(slot, pcm);
}
static void tetraSpeech(const float* pcm8k, bool first) {
    if (!voiceAuto.speaks(VoiceAuto::TetraTalk, first)) return;
    float pcm[160];
    for (int i = 0; i < 160; i++) pcm[i] = pcm8k[i] / 8;  // 16-bit speech to about mbelib's level, as M17Voice
    E().analog.voicePcm(1, pcm);
}
JNIEXPORT void JNICALL FN(setSignallingDecoder)(JNIEnv*, jobject, jint which) {  // 0 off, 1 D-STAR, 2 System Fusion, 3 P25 voice, 4 TETRA speech
    E().analog.setSignallingSink(nullptr);  // waits for a feed() in progress
    E().analog.setVoiceIqSink(nullptr);
    if (which == 1) {
        { std::lock_guard<std::mutex> l(voiceRetuneMtx); dstarRx.reset(); }
        dstarRx.setVoiceSink(dstarSpeech);
        E().analog.setSignallingSink([](const float* x, size_t n) { dstarRx.feed(x, n); });
    } else if (which == 2) {
        { std::lock_guard<std::mutex> l(voiceRetuneMtx); ysfRx.reset(); }
        ysfRx.setVoiceSink(ysfSpeech);
        E().analog.setSignallingSink([](const float* x, size_t n) { ysfRx.feed(x, n); });
    } else if (which == 3) {
        { std::lock_guard<std::mutex> l(voiceRetuneMtx); p25VoiceRx.reset(); p25p2Rx.reset(); }
        p25VoiceRx.setVoiceSink(p25Speech);
        p25p2Rx.setVoiceSink(p25p2Speech);
        E().analog.setSignallingSink([](const float* x, size_t n) { p25VoiceRx.feed(x, n); p25p2Rx.feed(x, n); });
    } else if (which == 4) {
        { std::lock_guard<std::mutex> l(voiceRetuneMtx); tetraVoiceRx.reset(); }
        tetraVoiceRx.setVoiceSink(tetraSpeech);
        E().analog.setVoiceIqSink([](const cf* x, size_t n) { tetraVoiceRx.feed(x, n); });
    }
}
// TETRA network display: decoder kept here, fed with the complex channel samples (AM 25 kHz filter)
static TetraDecoder tetraRx;
JNIEXPORT void JNICALL FN(setTetraDecoder)(JNIEnv*, jobject, jboolean on) {
    E().analog.setIqSink(nullptr);  // waits for a feed() in progress
    if (on) {
        tetraRx.setRecogniseOnly(false);  // the automatic voice choice may have left it recognising only
        tetraRx.reset();
        E().analog.setIqSink([](const std::complex<float>* x, size_t n) { tetraRx.feed(x, n); });
    }
}
/** Cell and decoder state, fields separated by 0x1F:
 *  valid|mcc|mnc|colour|systemCode|sharing|cellLoad|neighbourBcast|lateEntry|tn|fn|mn|sysinfo|dlHz|la|
 *  bsService|rxlevMin|txMax|ccFlag|hyperframe|syncs|sysinfos|crcErrors|bursts|locked|freqErrHz|quality|slots|
 *  band|carrier|offset|duplex|reverse|secondaryCch|accessParam|dlTimeout|extServices|authRequired|class1|class3|
 *  burstSlots|syncDue|syncHit|bschBlocks|bschBad|bnchBlocks|bnchBad|evm
 *  (hyperframe: 0 when ccFlag is set, the 16 bits are then a cipher key identifier, not passed on) */
JNIEXPORT jbyteArray JNICALL FN(tetraPoll)(JNIEnv* env, jobject) {
    TetraDecoder::Cell c = tetraRx.cell();
    TetraDecoder::Stats st = tetraRx.stats();
    char b[768];
    int n = snprintf(b, sizeof b, "%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%lld\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%ld\x1f%ld\x1f%ld\x1f%ld\x1f%d\x1f%.0f\x1f%.2f\x1f%s"
                     "\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%ld\x1f%ld\x1f%ld\x1f%ld\x1f%ld\x1f%ld\x1f%ld\x1f%.4f",
                     c.valid, c.mcc, c.mnc, c.colour, c.systemCode, c.sharing, c.cellLoad, c.neighbourBcast, c.lateEntry,
                     c.tn, c.fn, c.mn, c.sysinfo, c.dlHz, c.la, c.bsService, c.rxlevMin, c.txMax, c.ccFlag, c.hyperframe,
                     st.syncs, st.sysinfos, st.crcErrors, st.bursts, st.locked, st.freqErrHz, st.quality, st.slots,
                     c.band, c.carrier, c.offset, c.duplex, c.reverse, c.secondaryCch, c.accessParam, c.dlTimeout, c.extServices, c.authRequired, c.class1, c.class3,
                     st.burstSlots, st.syncDue, st.syncHit, st.bschBlocks, st.bschBad, st.bnchBlocks, st.bnchBad, st.evm);
    n = std::max(0, std::min(n, (int)sizeof b - 1));
    jbyteArray out = env->NewByteArray(n);
    if (!out) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(out, 0, n, reinterpret_cast<const jbyte*>(b));
    return out;
}
// Tetrapol network display: decoder kept here, fed with the complex channel samples (NFM 12.5 kHz)
static TetrapolDecoder tetrapolRx;
JNIEXPORT void JNICALL FN(setTetrapolDecoder)(JNIEnv*, jobject, jboolean on) {
    E().analog.setIqSink(nullptr);  // waits for a feed() in progress
    if (on) {
        tetrapolRx.reset();
        E().analog.setIqSink([](const std::complex<float>* x, size_t n) { tetrapolRx.feed(x, n); });
    }
}
/** Cell and decoder state, fields separated by 0x1F:
 *  valid|mode|ncsKo|homeOnly|experimental|countryCode|network|version|laMode|locId|bnId|cellFormat|rswId|bsId|cellBn|
 *  txMax|linkTimeout|pwrTxAdjust|rxlevAccess|systemTime|minRegClass|minServiceClass|superframeCpt|muxType|simulcast|
 *  doubleCoverage|channelId|band|scr|frames|syncs|sysinfos|crcErrors|dropped(search,pch,rch,sdch,notSysinfo)|decodedFrames|
 *  locked|superframe|freqErrHz */
JNIEXPORT jbyteArray JNICALL FN(tetrapolPoll)(JNIEnv* env, jobject) {
    TetrapolDecoder::Cell c = tetrapolRx.cell();
    TetrapolDecoder::Stats st = tetrapolRx.stats();
    char b[640];
    int n = snprintf(b, sizeof b,
                     "%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f"
                     "%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%d\x1f%d\x1f%.0f",
                     c.valid, c.mode, c.ncsKo, c.homeOnly, c.experimental, c.countryCode, c.network, c.version, c.laMode, c.locId,
                     c.bnId, c.cellFormat, c.rswId, c.bsId, c.cellBn, c.txMax, c.linkTimeout, c.pwrTxAdjust, c.rxlevAccess, c.systemTime,
                     c.minRegClass, c.minServiceClass, c.superframeCpt, c.muxType, c.simulcast, c.doubleCoverage, c.channelId, c.band, c.scr,
                     st.frames, st.syncs, st.sysinfos, st.crcErrors, st.dropped[0], st.dropped[1], st.dropped[2], st.dropped[3], st.dropped[4],
                     st.decodedFrames, st.locked, st.superframe, st.freqErrHz);
    n = std::max(0, std::min(n, (int)sizeof b - 1));
    jbyteArray out = env->NewByteArray(n);
    if (!out) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(out, 0, n, reinterpret_cast<const jbyte*>(b));
    return out;
}
// P25 network display: decoder kept here, fed with the complex channel samples (NFM 12.5 kHz)
static P25Decoder p25Rx;
JNIEXPORT void JNICALL FN(setP25Decoder)(JNIEnv*, jobject, jboolean on) {
    E().analog.setIqSink(nullptr);  // waits for a feed() in progress
    if (on) {
        p25Rx.reset();
        E().analog.setIqSink([](const std::complex<float>* x, size_t n) { p25Rx.feed(x, n); });
    }
}
/** Site and decoder state. Records separated by 0x1E: first the main record, fields separated by 0x1F:
 *  valid|nac|nsb|wacn|sysid|lra|channel|ssc|rfssValid|rfss|site|rfssSysid|rfssLra|rfssChannel|rfssSsc|netActive|ssb|svcAvail|svcSupp|prio|
 *  ccHz|syncs|nids|hdu|tdu|ldu|tsdu|pdu|tdulc|tsbks|crcErrors|parsed|droppedOpcode|droppedVendor|droppedProtected|locked|inverted|freqErrHz
 *  then one record per channel plan entry: I|iden|kind|baseHz|offsetHz|spacingHz|bandwidthHz|slots|tdma
 *  and one per neighbour: A|sysid|rfss|site|lra|channel|ssc|flags|frequencyHz */
JNIEXPORT jbyteArray JNICALL FN(p25Poll)(JNIEnv* env, jobject) {
    P25Decoder::Site s = p25Rx.site();
    P25Decoder::Stats st = p25Rx.stats();
    std::string out;
    char b[768];
    snprintf(b, sizeof b,
             "%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%lld\x1f"
             "%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%d\x1f%d\x1f%.0f",
             s.valid, s.nac, s.nsb, s.wacn, s.sysid, s.lra, s.channel, s.ssc, s.rfssValid, s.rfss, s.site, s.rfssSysid, s.rfssLra, s.rfssChannel,
             s.rfssSsc, s.netActive, s.ssb, s.svcAvail, s.svcSupp, s.prio, s.frequencyOf(s.nsb ? s.channel : s.rfssChannel),
             st.syncs, st.nids, st.du[0], st.du[1], st.du[2], st.du[3], st.du[4], st.du[5], st.tsbks, st.crcErrors, st.parsed,
             st.dropped[0], st.dropped[1], st.dropped[2], st.locked, st.inverted, st.freqErrHz);
    out += b;
    for (int i = 0; i < 16; i++) {
        const auto& d = s.iden[i];
        if (!d.valid) continue;
        snprintf(b, sizeof b, "\x1e" "I\x1f%d\x1f%d\x1f%lld\x1f%lld\x1f%d\x1f%d\x1f%d\x1f%d", i, d.kind, d.baseHz, d.offsetHz, d.spacingHz, d.bandwidthHz, d.slots, d.tdma);
        out += b;
    }
    for (const auto& a : s.adjacent) {
        snprintf(b, sizeof b, "\x1e" "A\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%d\x1f%lld", a.sysid, a.rfss, a.site, a.lra, a.channel, a.ssc, a.flags, s.frequencyOf(a.channel));
        out += b;
    }
    jbyteArray arr = env->NewByteArray((jsize)out.size());
    if (!arr) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(arr, 0, (jsize)out.size(), reinterpret_cast<const jbyte*>(out.data()));
    return arr;
}
// MPT1327 control channel display: decoder kept here, fed with the complex channel samples (NFM 12.5 kHz)
static Mpt1327Decoder mpt1327Rx;
JNIEXPORT void JNICALL FN(setMpt1327Decoder)(JNIEnv*, jobject, jboolean on) {
    E().analog.setIqSink(nullptr);  // waits for a feed() in progress
    if (on) {
        mpt1327Rx.reset();
        E().analog.setIqSink([](const std::complex<float>* x, size_t n) { mpt1327Rx.feed(x, n); });
    }
}
/** Decoder state, fields separated by 0x1F:
 *  locked|channel(0 none, 1 control SYNC, 2 traffic/data SYNT)|sys(-1 none)|syncs|good|bad|systemCodewords|dataCodewords|
 *  then the address codewords per message type in the order of Mpt1327Decoder::Msg */
JNIEXPORT jbyteArray JNICALL FN(mpt1327Poll)(JNIEnv* env, jobject) {
    Mpt1327Decoder::Stats st = mpt1327Rx.stats();
    char b[512];
    int n = snprintf(b, sizeof b, "%d\x1f%d\x1f%d\x1f%lld\x1f%lld\x1f%lld\x1f%lld\x1f%lld", st.locked, st.channel, st.sys, st.syncs, st.good, st.bad,
                     st.systemCodewords, st.dataCodewords);
    for (int i = 0; i < Mpt1327Decoder::MsgCount && n > 0 && n < (int)sizeof b; i++) n += snprintf(b + n, sizeof b - (size_t)n, "\x1f%lld", st.msg[i]);
    n = std::max(0, std::min(n, (int)sizeof b - 1));
    jbyteArray out = env->NewByteArray(n);
    if (!out) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(out, 0, n, reinterpret_cast<const jbyte*>(b));
    return out;
}
// HDLC 4800 data recogniser: kept here, fed with the complex channel samples (NFM 12.5 kHz); counts only
static Hdlc4800Decoder hdlc4800Rx;
JNIEXPORT void JNICALL FN(setHdlc4800Decoder)(JNIEnv*, jobject, jboolean on) {
    E().analog.setIqSink(nullptr);  // waits for a feed() in progress
    if (on) {
        hdlc4800Rx.reset();
        E().analog.setIqSink([](const std::complex<float>* x, size_t n) { hdlc4800Rx.feed(x, n); });
    }
}
/** Recogniser state, fields separated by 0x1F (a value that is not known yet is "-"):
 *  state(0 nothing, 1 recognised, 2 sparse link)|modulation(0 none, 1 phase, 2 frequency)|frames|frames per second|min octets|max octets|grid ms (0 none)|
 *  SNR dB of the last frame|lowest|highest|then the frames per length in octets 0..63 (63: 63 and more) */
JNIEXPORT jbyteArray JNICALL FN(hdlc4800Poll)(JNIEnv* env, jobject) {
    const Hdlc4800Decoder::Stats st = hdlc4800Rx.stats();
    char b[1024];
    char snr[3][16];
    const float v[3] = {st.snrDb, st.minSnrDb, st.maxSnrDb};
    for (int i = 0; i < 3; i++) {
        if (std::isfinite(v[i])) snprintf(snr[i], sizeof snr[i], "%.1f", v[i]);
        else snprintf(snr[i], sizeof snr[i], "-");
    }
    int n = snprintf(b, sizeof b, "%d\x1f%d\x1f%lld\x1f%.2f\x1f%d\x1f%d\x1f%.2f\x1f%s\x1f%s\x1f%s", st.recognised ? 1 : st.sparse ? 2 : 0, st.modulation, st.frames, st.perSecond,
                     st.minOctets, st.maxOctets, st.gridMs, snr[0], snr[1], snr[2]);
    for (int i = 0; i < Hdlc4800Decoder::kLenBins && n > 0 && n < (int)sizeof b; i++) n += snprintf(b + n, sizeof b - (size_t)n, "\x1f%lld", st.lengths[i]);
    n = std::max(0, std::min(n, (int)sizeof b - 1));
    jbyteArray out = env->NewByteArray(n);
    if (!out) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(out, 0, n, reinterpret_cast<const jbyte*>(b));
    return out;
}
// Wireless M-Bus recogniser (engine mode Wmbus): counts only, see WmbusRx::record for the fields
JNIEXPORT jbyteArray JNICALL FN(wmbusPoll)(JNIEnv* env, jobject) {
    const std::string r = WmbusRx::record(E().wmbus.stats());
    jbyteArray out = env->NewByteArray((jsize)r.size());
    if (!out) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(out, 0, (jsize)r.size(), reinterpret_cast<const jbyte*>(r.data()));
    return out;
}
// DECT band occupancy (engine mode Dect): counters of burst energy only, see DectRx::record
JNIEXPORT jbyteArray JNICALL FN(dectPoll)(JNIEnv* env, jobject) {
    const std::string r = DectRx::record(E().dect.stats());
    jbyteArray out = env->NewByteArray((jsize)r.size());
    if (!out) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(out, 0, (jsize)r.size(), reinterpret_cast<const jbyte*>(r.data()));
    return out;
}
// Analogue television (engine mode Tv): FM or AM, de-emphasis
JNIEXPORT void JNICALL FN(tvConfig)(JNIEnv*, jobject, jboolean fm, jboolean deemph) {
    E().tv.setDeemphasis(deemph);
    E().setTv(fm);
}
// its state: [lines (0: no line sync), fields, colour, interlaced, inverted, SNR in tenths of a dB,
// pictures, sound carrier in Hz (0: none), carrier's offset in Hz (AM), FM]
JNIEXPORT jintArray JNICALL FN(tvStatus)(JNIEnv* env, jobject) {
    const Cvbs::Status s = E().tv.video.status();
    const jint v[10] = {s.locked ? s.lines : 0, s.fields, s.colour, s.interlaced, s.inverted, (jint)(10 * s.snrDb), (jint)s.frames,
                        E().tv.soundHz(), (jint)E().tv.carrierHz(), E().tv.fm()};
    jintArray out = env->NewIntArray(10);
    if (out) env->SetIntArrayRegion(out, 0, 10, v);
    return out;
}
// The last picture into px (720 x 576, ARGB) when newer than seq: number * 1000 + height; else 0
JNIEXPORT jlong JNICALL FN(tvPicture)(JNIEnv* env, jobject, jintArray px, jlong seq) {
    static thread_local std::vector<uint32_t> buf;
    uint32_t s = (uint32_t)seq;
    int h = 0;
    if (!E().tv.video.picture(buf, &h, &s) || env->GetArrayLength(px) < (jsize)buf.size()) return 0;
    env->SetIntArrayRegion(px, 0, (jsize)buf.size(), reinterpret_cast<const jint*>(buf.data()));
    return (jlong)s * 1000 + h;
}
// DVB-S/S2 (engine mode Dvbs): input rate, symbol rate (0: automatic), the signal's place from the
// stick's centre, how far around it to look
JNIEXPORT void JNICALL FN(dvbsConfig)(JNIEnv*, jobject, jint rate, jint symbolRate, jint offsetHz, jint rangeHz) { E().setDvbs(rate, symbolRate, offsetHz, rangeHz); }
static jbyteArray bytesOf(JNIEnv* env, const std::string& r) {
    jbyteArray out = env->NewByteArray((jsize)r.size());
    if (out) env->SetByteArrayRegion(out, 0, (jsize)r.size(), reinterpret_cast<const jbyte*>(r.data()));
    return out;
}
// its state, fields separated by 0x1F (DvbsRx::state)
JNIEXPORT jbyteArray JNICALL FN(dvbsPoll)(JNIEnv* env, jobject) { return bytesOf(env, E().dvbs.state()); }
// some symbols after the carrier recovery: x, y, x, y ...
JNIEXPORT jfloatArray JNICALL FN(dvbsPoints)(JNIEnv* env, jobject) {
    const std::vector<cf> p = E().dvbs.points();
    jfloatArray out = env->NewFloatArray((jsize)(2 * p.size()));
    if (out) env->SetFloatArrayRegion(out, 0, (jsize)(2 * p.size()), reinterpret_cast<const jfloat*>(p.data()));
    return out;
}
// DVB-T (engine mode Dvbt): input rate, channel width, the channel's middle from the stick's centre,
// the second stream of a hierarchical signal
JNIEXPORT void JNICALL FN(dvbtConfig)(JNIEnv*, jobject, jint rate, jint widthHz, jint offsetHz, jboolean low) { E().setDvbt(rate, widthHz, offsetHz, low); }
JNIEXPORT jbyteArray JNICALL FN(dvbtPoll)(JNIEnv* env, jobject) { return bytesOf(env, E().dvbt.state()); }
// DVB-T2 (engine mode Dvbt2): input rate, channel width, the channel's middle from the stick's centre,
// the PLP to follow (-1: the first with data)
JNIEXPORT void JNICALL FN(dvbt2Config)(JNIEnv*, jobject, jint rate, jint widthHz, jint offsetHz, jint plp) { E().setDvbt2(rate, widthHz, offsetHz, plp); }
JNIEXPORT jbyteArray JNICALL FN(dvbt2Poll)(JNIEnv* env, jobject) { return bytesOf(env, E().dvbt2.state()); }
// The transport stream player (ts_player.h), for every receiver that feeds it
JNIEXPORT jbyteArray JNICALL FN(tsPoll)(JNIEnv* env, jobject) { return bytesOf(env, E().ts.state()); }
JNIEXPORT void JNICALL FN(tsSelect)(JNIEnv*, jobject, jint service) { E().ts.select(service); }
// The next access unit of H.264 or H.265 into the direct buffer; info: [stream type, time stamp in
// 90 kHz (tsClock() says when that is), 1 parameter sets in it (2: first after a gap), width, height]. Returns its size, 0: none, -size: too large.
JNIEXPORT jint JNICALL FN(tsVideoUnit)(JNIEnv* env, jobject, jobject buf, jlongArray info) {
    uint8_t* p = static_cast<uint8_t*>(env->GetDirectBufferAddress(buf));
    if (!p) return 0;
    TsPlayer::Unit u;
    const long n = E().ts.videoUnit(p, (size_t)env->GetDirectBufferCapacity(buf), &u);
    if (n > 0) {
        const jlong v[5] = {u.codec, u.pts, u.key, u.size.w, u.size.h};
        env->SetLongArrayRegion(info, 0, 5, v);
    }
    return (jint)n;
}
// Monotonic time in ns of the time stamp 0
JNIEXPORT jlong JNICALL FN(tsClock)(JNIEnv*, jobject) { return E().ts.showAt(0); }
// The MPEG-1/2 picture due now as ARGB, null: no new one; info: [width, height, pixel aspect w, h]
JNIEXPORT jintArray JNICALL FN(tsPicture)(JNIEnv* env, jobject, jintArray info) {
    static thread_local std::vector<uint32_t> buf;
    Mpeg2Video::Size s;
    if (!E().ts.picture(buf, &s)) return nullptr;
    const jint v[4] = {s.w, s.h, s.parW, s.parH};
    env->SetIntArrayRegion(info, 0, 4, v);
    jintArray out = env->NewIntArray((jsize)buf.size());
    if (out) env->SetIntArrayRegion(out, 0, (jsize)buf.size(), reinterpret_cast<const jint*>(buf.data()));
    return out;
}
// LoRa receiver (engine mode Lora): what to receive, "hz,bw,sf;hz,bw,sf"
JNIEXPORT void JNICALL FN(loraConfig)(JNIEnv* env, jobject, jstring s) {
    const char* c = env->GetStringUTFChars(s, nullptr);
    if (!c) return;
    E().lora.configure(LoraRx::parse(c));
    env->ReleaseStringUTFChars(s, c);
}
// its counts and the packets since the last call, see LoraRx::poll for the fields
JNIEXPORT jbyteArray JNICALL FN(loraPoll)(JNIEnv* env, jobject) {
    const std::string r = E().lora.poll();
    jbyteArray out = env->NewByteArray((jsize)r.size());
    if (!out) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(out, 0, (jsize)r.size(), reinterpret_cast<const jbyte*>(r.data()));
    return out;
}
// Iridium recogniser (engine mode Iridium): counts only, see IridiumRx::record for the fields
JNIEXPORT jbyteArray JNICALL FN(iridiumPoll)(JNIEnv* env, jobject) {
    const std::string r = IridiumRx::record(E().iridium.stats());
    jbyteArray out = env->NewByteArray((jsize)r.size());
    if (!out) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(out, 0, (jsize)r.size(), reinterpret_cast<const jbyte*>(r.data()));
    return out;
}
// M17: decoder and Codec 2 speech kept here, fed through the receiver's signalling sink; the
// speech goes to the same output as DMR's (voicePcm, then level, 48 kHz and playout buffer)
static M17Decoder m17Rx;
static FreedvReceiver freedvRx;
static std::atomic<bool> freedvRetuned{false};
static M17Voice m17Voice;  // used only on the processing thread, inside the sink
// Every frequency change of the receiver (AnalogRx::voiceRetuned, under its lock): the decoders
// kept here end a call when it is another channel, as the ones inside AnalogRx do
static void voiceRetuned(int64_t hz) {
    std::lock_guard<std::mutex> l(voiceRetuneMtx);
    dstarRx.retuned(hz);
    ysfRx.retuned(hz);
    m17Rx.retuned(hz);
    p25VoiceRx.retuned(hz);
    p25p2Rx.retuned(hz);
    freedvRetuned = true;
    tetraVoiceRx.retuned(hz);
    voiceAuto.retuned(hz);
}
// M17's Codec 2 speech to the output; in the automatic choice only once M17 has won
static void m17Speech(int codec, const uint8_t* payload, bool first) {
    if (!voiceAuto.plays(VoiceAuto::M17)) return;
    float pcm[320];
    m17Voice.frame(codec, payload, first, pcm);
    E().analog.voicePcm(1, pcm);
    E().analog.voicePcm(1, pcm + 160);
}
JNIEXPORT void JNICALL FN(setM17Decoder)(JNIEnv*, jobject, jboolean on) {
    E().analog.setSignallingSink(nullptr);  // waits for a feed() in progress
    if (!on) return;
    { std::lock_guard<std::mutex> l(voiceRetuneMtx); m17Rx.reset(); }
    m17Rx.setVoiceSink(m17Speech);
    E().analog.setSignallingSink([](const float* x, size_t n) { m17Rx.feed(x, n); });
}
// FreeDV on the USB/LSB audio of the radio. Its speech plays while a mode is held, the SSB audio else.
JNIEXPORT void JNICALL FN(setFreedvDecoder)(JNIEnv*, jobject, jboolean on) {
    E().analog.setSsbVoice(nullptr);  // waits for a feed() in progress
    if (!on) { freedvRx.start(0); return; }
    freedvRx.start((1u << FreedvReceiver::kModes) - 1);
    freedvRetuned = false;
    E().analog.setSsbVoice([speech = std::vector<int16_t>(), pos = (size_t)0](const float* x, size_t n) mutable {
        if (freedvRetuned.exchange(false)) { freedvRx.retuned(); speech.clear(); pos = 0; }
        freedvRx.feed(x, n, speech);
        // 20 ms at a time: 8 kHz, of RADE 16 kHz
        const size_t frame = freedvRx.wide() ? 320 : 160;
        for (; speech.size() - pos >= frame; pos += frame) {
            float pcm[320];
            for (size_t i = 0; i < frame; i++) pcm[i] = speech[pos + i];
            if (frame == 320) E().analog.voicePcm16(pcm); else E().analog.voicePcm(1, pcm);
        }
        speech.erase(speech.begin(), speech.begin() + (long)pos);
        pos = 0;
        if (freedvRx.state().mode < 0) speech.clear();
        return freedvRx.state().mode >= 0;
    });
}
// "mode|SNR in dB|text of the station", mode: 0 1600, 1 700C, 2 700D, 3 700E, 4 RADE V1, 5 RADE V2; empty while none is held
JNIEXPORT jstring JNICALL FN(freedvState)(JNIEnv* env, jobject) {
    const FreedvReceiver::State s = freedvRx.state();
    if (s.mode < 0) return javaString(env, "");
    char b[128];
    snprintf(b, sizeof b, "%d|%.0f|%s", s.mode, s.snrDb, s.text.c_str());
    return javaString(env, b);
}
// mask: bit k = the voice mode of ordinal k (DMR, dPMR, NXDN48, NXDN96, D-STAR, YSF, M17, P25,
// TETRA) is a candidate, bit 9 = recognise TETRA, Tetrapol and P25, bit 10 = play analogue FM when the channel
// carries no digital signal; 0 = off (the decoder switches apply)
JNIEXPORT void JNICALL FN(setVoiceAuto)(JNIEnv*, jobject, jint mask) {
    E().analog.setVoiceAuto(nullptr, nullptr);  // waits for a feed() in progress
    if (mask == 0) { voiceAuto.stop(); return; }
    E().analog.setSignallingSink(nullptr);
    E().analog.setVoiceIqSink(nullptr);
    m17Rx.setVoiceSink(m17Speech);  // nothing feeds M17, D-STAR, YSF, P25 or TETRA now
    dstarRx.setVoiceSink(dstarSpeech);
    ysfRx.setVoiceSink(ysfSpeech);
    p25VoiceRx.setVoiceSink(p25Speech);
    p25p2Rx.setVoiceSink(p25p2Speech);
    tetraVoiceRx.setVoiceSink(tetraSpeech);
    VoiceAuto::Decoders d;
    d.dmr = &E().analog.dmr;
    d.dpmr = &E().analog.dpmr;
    d.nxdn48 = &E().analog.nxdn;
    d.nxdn96 = &E().analog.nxdnHi;
    d.dstar = &dstarRx;
    d.ysf = &ysfRx;
    d.m17 = &m17Rx;
    d.tetra = &tetraRx;
    d.tetrapol = &tetrapolRx;
    d.p25 = &p25Rx;
    d.p25Voice = &p25VoiceRx;
    d.p25Phase2 = &p25p2Rx;
    d.tetraVoice = &tetraVoiceRx;
    voiceAuto.start((unsigned)mask, d);
    E().analog.setVoiceAuto([](const cf* pre, const cf* chan, const float* disc, size_t n, int hz, bool carrier) { voiceAuto.feed(pre, chan, disc, n, hz, carrier); },
                            [](int k) { return voiceAuto.plays(k); }, [] { return voiceAuto.fm(); });
}
/** What the automatic choice found: [voice mode ordinal + 1 or 0 for none, system + 1 (1 TETRA,
 *  2 TETRA DMO, 3 Tetrapol, 4 P25) or 0, DMO bursts per second, ms since the last DMO burst or -1,
 *  1 analogue FM plays or 0] */
JNIEXPORT jfloatArray JNICALL FN(voiceAutoPoll)(JNIEnv* env, jobject) {
    const VoiceAuto::State st = voiceAuto.state();
    jfloat v[5] = {(jfloat)(st.kind + 1), (jfloat)(st.system + 1), st.dmoPerSecond, (jfloat)st.dmoAgeMs, st.fm ? 1.f : 0.f};
    jfloatArray r = env->NewFloatArray(5);
    if (!r) return nullptr;  // out of memory: exception pending in Java
    env->SetFloatArrayRegion(r, 0, 5, v);
    return r;
}
/** Digital voice events, one per line. DMR: D|kind(H/V/E)|slot|cc|src|dst|group|encrypted|latitude|longitude|talker alias
 *  (position in degrees or two empty fields; the alias is the last field and holds no '|')  dPMR: P|kind(V/I/E)|called|calling
 *  D-STAR: S|kind(V start / H more known / E end)|MY|suffix|UR|RPT1|RPT2|latitude|longitude|text
 *  System Fusion: Y|kind(V/H/E)|source|destination|downlink|uplink|data type|call mode|DG-ID
 *  Each S and Y record tells all that is known of the transmission; fields not received are empty.
 *  M17: M|kind(V start / H more known / E end)|source|destination|type|CAN|encrypted|signed|latitude|longitude|originator|reflector|text
 *  (type: V voice 3200, W voice + data 1600, D data, P packet, empty = LSF not yet received; CAN -1 = unknown;
 *  each M record tells all that is known of the transmission; the text is the last field and holds no '|')
 *  P25: A|kind(V start / H more known / E end)|NAC|caller|talk group or called unit|group|encrypted|emergency|time slot (IDs 0 = not known yet; slot 1/2 in phase 2, 0 in phase 1)
 *  P25 phase 2: T|state|WACN|system ID|NAC while such a signal is there; state 1 = the values its scrambling needs are
 *  not found (yet), nothing of it can be read, the values are 0; 2 = read with these values
 *  TETRA: T|kind(V start / H more known / E end)|1 Direct Mode or 0 base station|timeslot|MCC|MNC|caller|called group or radio|encrypted
 *  DMR Capacity Plus: C|cc|linked|rest LSN|site|neighbours as site:rest separated by ','|busy logical slots as
 *  LSN:G:talk group or LSN:P:radio ID (private or data call) separated by ',' ("" none, "?" not known); 0 = not known.
 *  At most one per poll, when a Capacity Plus CSBK came since the last one and the system was seen at least twice
 *  NXDN: N|kind(V/H/E)|RAN|source|destination|group|encrypted|EFR|baud (RAN -1 and IDs 0 = not known yet; baud 2400 NXDN48, 4800 NXDN96)
 *  NXDN control channel: Q|RAN|category (0 global, 2 regional, 1 local)|system code|site code; at most one per poll,
 *  when a CAC with the site's Location ID came since the last one and the site was seen at least twice */
JNIEXPORT jstring JNICALL FN(digitalVoicePoll)(JNIEnv* env, jobject) {
    std::string s;
    char line[160];
    for (auto& e : E().analog.dmr.poll()) {
        char k = e.kind == DmrDecoder::Event::Header ? 'H' : e.kind == DmrDecoder::Event::VoiceStart ? 'V' : 'E';
        snprintf(line, sizeof line, "D|%c|%d|%d|%u|%u|%d|%d|", k, e.slot, e.colorCode, e.src, e.dst, e.group ? 1 : 0, e.encrypted ? 1 : 0);
        s += line;
        if (e.position) snprintf(line, sizeof line, "%.5f|%.5f|", e.latitude, e.longitude);
        s += e.position ? line : "||";
        s += field(e.alias, "|") + "\n";
    }
    DmrDecoder::CapacityPlus cap;
    if (E().analog.dmr.capacityPlus(&cap)) {
        snprintf(line, sizeof line, "C|%d|%d|%d|%d|", cap.colorCode, cap.linked ? 1 : 0, cap.rest, cap.site);
        s += line;
        for (int i = 0; i < cap.neighbours; i++) {
            snprintf(line, sizeof line, "%s%d:%d", i ? "," : "", cap.neighbourSite[i], cap.neighbourRest[i]);
            s += line;
        }
        s += "|";
        if (!cap.busyKnown) s += "?";
        for (int i = 0; cap.busyKnown && i < cap.busyCount; i++) {
            snprintf(line, sizeof line, "%s%d:%c:%d", i ? "," : "", cap.busy[i].lsn, cap.busy[i].priv ? 'P' : 'G', cap.busy[i].id);
            s += line;
        }
        s += "\n";
    }
    for (auto& e : E().analog.dpmr.poll()) {
        char k = e.kind == DpmrDecoder::Event::VoiceStart ? 'V' : e.kind == DpmrDecoder::Event::Ids ? 'I' : 'E';
        s += std::string("P|") + k + "|" + field(e.called, "|") + "|" + field(e.calling, "|") + "\n";
    }
    for (NxdnDecoder* nx : {&E().analog.nxdn, &E().analog.nxdnHi}) {
        for (auto& e : nx->poll()) {
            const char k = e.kind == NxdnDecoder::Event::VoiceStart ? 'V' : e.kind == NxdnDecoder::Event::Header ? 'H' : 'E';
            snprintf(line, sizeof line, "N|%c|%d|%u|%u|%d|%d|%d|%d\n", k, e.ran, e.src, e.dst, e.group ? 1 : 0, e.encrypted ? 1 : 0, e.efr ? 1 : 0, nx->rate());
            s += line;
        }
        NxdnDecoder::Site site;
        if (nx->site(&site)) {
            snprintf(line, sizeof line, "Q|%d|%d|%u|%u\n", site.ran, site.category, site.system, site.site);
            s += line;
        }
    }
    static const char kKind[] = {'V', 'H', 'E'};
    for (auto& e : dstarRx.poll()) {
        s += std::string("S|") + kKind[e.kind] + "|" + field(e.my, "|") + "|" + field(e.suffix, "|") + "|" + field(e.ur, "|") + "|" + field(e.rpt1, "|") + "|" + field(e.rpt2, "|") + "|";
        if (e.position) snprintf(line, sizeof line, "%.5f|%.5f|", e.latitude, e.longitude);
        s += e.position ? line : "||";
        s += field(e.text, "|") + "\n";
    }
    for (auto& e : ysfRx.poll()) {
        s += std::string("Y|") + kKind[e.kind] + "|" + field(e.src, "|") + "|" + field(e.dst, "|") + "|" + field(e.down, "|") + "|" + field(e.up, "|");
        snprintf(line, sizeof line, "|%d|%d|%d\n", e.dataType, e.callMode, e.squelch);
        s += line;
    }
    for (auto& e : p25VoiceRx.poll()) {
        snprintf(line, sizeof line, "A|%c|%d|%u|%u|%d|%d|%d|0\n", kKind[e.kind], e.nac, e.src, e.dst, e.group ? 1 : 0, e.encrypted ? 1 : 0, e.emergency ? 1 : 0);
        s += line;
    }
    for (auto& e : p25p2Rx.poll()) {
        snprintf(line, sizeof line, "A|%c|%d|%u|%u|%d|%d|%d|%d\n", kKind[e.kind], e.nac, e.src, e.dst, e.group ? 1 : 0, e.encrypted ? 1 : 0, e.emergency ? 1 : 0, e.slot);
        s += line;
    }
    const P25Phase2Decoder::Status p2 = p25p2Rx.status();
    if (p2.state != P25Phase2Decoder::Status::None && voiceAuto.plays(VoiceAuto::P25Voice)) {
        snprintf(line, sizeof line, "T|%d|%d|%d|%d\n", p2.state, p2.wacn, p2.sysid, p2.nac);
        s += line;
    }
    for (auto& e : tetraVoiceRx.poll()) {
        snprintf(line, sizeof line, "T|%c|%d|%d|%d|%d|%u|%u|%d\n", kKind[e.kind], e.direct ? 1 : 0, e.slot, e.mcc, e.mnc, e.src, e.dst, e.encrypted ? 1 : 0);
        s += line;
    }
    for (auto& e : m17Rx.poll()) {
        static const char kKind[] = {'V', 'H', 'E'};
        const char* type = !e.lsf ? "" : e.packet ? "P" : e.dataType == 2 ? "V" : e.dataType == 3 ? "W" : e.dataType == 1 ? "D" : "?";
        s += std::string("M|") + kKind[e.kind] + "|" + field(e.src, "|") + "|" + field(e.dst, "|") + "|" + type;
        snprintf(line, sizeof line, "|%d|%d|%d|", e.lsf ? e.can : -1, e.encrypted ? 1 : 0, e.isSigned ? 1 : 0);
        s += line;
        if (e.position) snprintf(line, sizeof line, "%.5f|%.5f|", e.latitude, e.longitude);
        s += e.position ? line : "||";
        s += field(e.originator, "|") + "|" + field(e.reflector, "|") + "|" + field(e.text, "|") + "\n";
    }
    return javaString(env, s);
}
JNIEXPORT void JNICALL FN(setNoiseReduction)(JNIEnv*, jobject, jint level) { E().analog.setNoiseReduction(level); }
JNIEXPORT void JNICALL FN(setBiasTee)(JNIEnv*, jobject, jboolean on) { E().setBiasTee(on); }
JNIEXPORT void JNICALL FN(setDirectSampling)(JNIEnv*, jobject, jboolean on) { E().setDirectSampling(on); }
// Tuner IF filter: narrow on/off, whole band (scanner, searches), state and width
JNIEXPORT void JNICALL FN(setTunerFilter)(JNIEnv*, jobject, jboolean on) { E().setTunerFilter(on); }
JNIEXPORT void JNICALL FN(setTunerFilterWhole)(JNIEnv*, jobject, jboolean whole) { E().setTunerFilterWhole(whole); }
JNIEXPORT jintArray JNICALL FN(tunerFilter)(JNIEnv* env, jobject) {
    int v[4];
    E().tunerFilter(v);
    jint j[4] = {v[0], v[1], v[2], v[3]};
    jintArray r = env->NewIntArray(4);
    if (!r) return nullptr;
    env->SetIntArrayRegion(r, 0, 4, j);
    return r;
}
JNIEXPORT void JNICALL FN(setMode)(JNIEnv*, jobject, jint m) { E().setMode((Mode)m); }
JNIEXPORT void JNICALL FN(setVolume)(JNIEnv*, jobject, jfloat v) { E().audio.setVolume(v); }

// Sync words of the digital voice decoders found so far (the channel scan checks whether a
// channel carries the chosen mode); M17 counts frames that passed their checks
JNIEXPORT jlong JNICALL FN(voiceSyncs)(JNIEnv*, jobject) { return E().analog.dmr.syncs() + E().analog.dpmr.syncs() + E().analog.nxdn.syncs() + E().analog.nxdnHi.syncs() + dstarRx.syncs() + ysfRx.syncs() + m17Rx.syncs() + p25VoiceRx.syncs() + p25p2Rx.syncs() + tetraVoiceRx.good(); }
// the phase that was heard last (a channel carries one of them)
static float p25Dc() {
    const P25Phase2Decoder::Status s = p25p2Rx.status();
    return s.state != P25Phase2Decoder::Status::None || p25VoiceRx.syncs() == 0 ? p25p2Rx.syncDc() : p25VoiceRx.syncDc();
}
// How far beside the tuned frequency the carrier was at the last sync of a decoder (Hz, positive:
// above): 0 DMR, 1 dPMR, 2 NXDN (the NXDN96 one when the automatic choice found NXDN96), 3 D-STAR,
// 4 System Fusion, 5 M17, 6 P25 (TETRA tells none: 0); the discriminator's DC there
JNIEXPORT jfloat JNICALL FN(voiceOffsetHz)(JNIEnv*, jobject, jint decoder) {
    const NxdnDecoder& nxdn = voiceAuto.on() && voiceAuto.plays(VoiceAuto::Nxdn96) ? E().analog.nxdnHi : E().analog.nxdn;
    const float dc = decoder == 0 ? E().analog.dmr.syncDc() : decoder == 1 ? E().analog.dpmr.syncDc() : decoder == 2 ? nxdn.syncDc()
                   : decoder == 3 ? dstarRx.syncDc() : decoder == 4 ? ysfRx.syncDc() : decoder == 5 ? m17Rx.syncDc() : decoder == 6 ? p25Dc() : 0.f;
    return dc * 10000.f;  // nfmScale: 1.0 = 10 kHz
}
// NFM tone squelch: mode 0 noise, 1 CTCSS (tone index), 2 DCS (code, negative = inverted)
JNIEXPORT void JNICALL FN(setToneSquelch)(JNIEnv*, jobject, jint mode, jint value) { E().analog.setToneSquelch(mode, value); }
// heard signalling: [CTCSS index or -1, DCS code (negative = inverted) or 0]
JNIEXPORT jintArray JNICALL FN(toneHeard)(JNIEnv* env, jobject) {
    jint v[2] = {E().analog.heardCtcss(), E().analog.heardDcs()};
    jintArray r = env->NewIntArray(2);
    if (!r) return nullptr;  // out of memory: exception pending in Java
    env->SetIntArrayRegion(r, 0, 2, v);
    return r;
}
JNIEXPORT void JNICALL FN(setAnalogNarrow)(JNIEnv*, jobject, jboolean on, jboolean restart) { E().setAnalogNarrow(on, restart); }
JNIEXPORT jlong JNICALL FN(analogTune)(JNIEnv*, jobject, jlong hz) { return E().analogTune(hz); }
JNIEXPORT jlong JNICALL FN(analogFollow)(JNIEnv*, jobject, jlong hz) { return E().analogFollow(hz); }
JNIEXPORT void JNICALL FN(setHwFrequency)(JNIEnv*, jobject, jlong hz) { E().setHwFrequency(hz); }
JNIEXPORT jlong JNICALL FN(centerFrequency)(JNIEnv*, jobject) { return E().centerFrequency(); }
JNIEXPORT jint JNICALL FN(sampleRate)(JNIEnv*, jobject) { return (jint)E().sampleRate(); }

JNIEXPORT void JNICALL FN(setDemod)(JNIEnv*, jobject, jint d, jint bw) {
    E().analog.setDemod((Demod)d, bw);
    E().refreshTunerFilter();  // another channel width
}
JNIEXPORT void JNICALL FN(setSquelch)(JNIEnv*, jobject, jfloat db) { E().analog.setSquelch(db); }
JNIEXPORT void JNICALL FN(setStereo)(JNIEnv*, jobject, jboolean on) { E().analog.setStereo(on); }
JNIEXPORT void JNICALL FN(setDeemphasis)(JNIEnv*, jobject, jfloat us) { E().analog.setDeemphasis(us); }
JNIEXPORT jfloat JNICALL FN(signalDb)(JNIEnv*, jobject) { return E().analog.signalDb(); }
JNIEXPORT jboolean JNICALL FN(stereoLocked)(JNIEnv*, jobject) { return E().analog.stereoLocked(); }
// Scanner: [quality 0..1 (-1 = no detector for this mode), present 0/1, modulated 0/1, decision counter]
JNIEXPORT jfloatArray JNICALL FN(scanDetect)(JNIEnv* env, jobject) {
    const auto& d = E().analog.detector();
    float v[4] = {d.quality(), d.present() ? 1.f : 0.f, d.modulated() ? 1.f : 0.f, (float)d.seq()};
    jfloatArray r = env->NewFloatArray(4);
    if (!r) return nullptr;  // out of memory: exception pending in Java
    env->SetFloatArrayRegion(r, 0, 4, v);
    return r;
}
// UKW: [filter width Hz, stereo share 0..1, CNR dB, neighbour dB (200 kHz), neighbour dB (100 kHz),
//       carrier offset Hz (NaN = no clean estimate), estimate counter]
JNIEXPORT jfloatArray JNICALL FN(wfmStatus)(JNIEnv* env, jobject) {
    auto& a = E().analog;
    float v[7] = {(float)a.wfmBandwidth(), a.stereoShare(), a.wfmCnrDb(), a.wfmAdjDb(), a.wfmNearDb(),
                  a.wfmCarrierHz(), (float)a.wfmCarrierSeq()};
    jfloatArray r = env->NewFloatArray(7);
    if (!r) return nullptr;  // out of memory: exception pending in Java
    env->SetFloatArrayRegion(r, 0, 7, v);
    return r;
}
// SNR of the analog channel in dB (NaN right after tuning or a mode change)
JNIEXPORT jfloat JNICALL FN(channelSnr)(JNIEnv*, jobject) { return E().analog.snrDb(); }
// Spur filter: on/off, confirmed lines, notches working on the current channel, comb spacing, forget all
JNIEXPORT void JNICALL FN(setSpurFilter)(JNIEnv*, jobject, jboolean on) { E().spurs.setEnabled(on); }
JNIEXPORT jint JNICALL FN(spurCount)(JNIEnv*, jobject) { return E().spurs.count(); }
JNIEXPORT jint JNICALL FN(spursActive)(JNIEnv*, jobject) { return E().spursActive(); }
JNIEXPORT jdouble JNICALL FN(spurCombHz)(JNIEnv*, jobject) { return E().spurs.combHz(); }
JNIEXPORT void JNICALL FN(spurReset)(JNIEnv*, jobject) { E().spurs.reset(); }
// Active lines for the display: [hz, width Hz, level dBFS, origin (0 automatic, 1 marked by hand, 2 factory calibration),
// filtered (1: removed from the signal right now and hidden in the waterfall, 0: listed only)] per line
JNIEXPORT jdoubleArray JNICALL FN(spurLines)(JNIEnv* env, jobject) {
    std::vector<jdouble> v;
    for (auto& a : E().spurs.active()) {
        v.push_back(a.hz); v.push_back(a.widthHz); v.push_back(a.levelDb); v.push_back(a.factory ? 2 : a.manual ? 1 : 0); v.push_back(a.filtered ? 1 : 0);
    }
    jdoubleArray r = env->NewDoubleArray((jsize)v.size());
    if (!r) return nullptr;
    env->SetDoubleArrayRegion(r, 0, (jsize)v.size(), v.data());
    return r;
}
// Marking by hand: [code, hz, width Hz, dB above noise]; restore, remove, list [hz, width, ...]
JNIEXPORT jdoubleArray JNICALL FN(spurMark)(JNIEnv* env, jobject, jdouble hz, jdouble searchHz) {
    SpurMark m = E().markSpur(hz, searchHz);
    jdouble v[4] = {(jdouble)m.code, m.hz, m.widthHz, m.promDb};
    jdoubleArray r = env->NewDoubleArray(4);
    if (!r) return nullptr;
    env->SetDoubleArrayRegion(r, 0, 4, v);
    return r;
}
JNIEXPORT void JNICALL FN(spurManualAdd)(JNIEnv*, jobject, jdouble hz, jfloat width) { E().spurs.addManual(hz, width); }
JNIEXPORT void JNICALL FN(spurManualRemove)(JNIEnv*, jobject, jdouble hz) { E().spurs.removeManual(hz); }
JNIEXPORT jdoubleArray JNICALL FN(spurManualList)(JNIEnv* env, jobject) {
    std::vector<jdouble> v;
    for (auto& l : E().spurs.manualLines()) { v.push_back(l.hz); v.push_back(l.widthHz); }
    jdoubleArray r = env->NewDoubleArray((jsize)v.size());
    if (!r) return nullptr;
    env->SetDoubleArrayRegion(r, 0, (jsize)v.size(), v.data());
    return r;
}
// Lines of the factory calibration for the notches: [hz, width Hz, level dBFS, ...]
JNIEXPORT void JNICALL FN(spurFactorySet)(JNIEnv* env, jobject, jdoubleArray v) {
    std::vector<SpurLine> lines;
    if (v) {
        jsize n = env->GetArrayLength(v);
        std::vector<jdouble> d((size_t)n);
        env->GetDoubleArrayRegion(v, 0, n, d.data());
        for (jsize i = 0; i + 2 < n; i += 3) {
            SpurLine s;
            s.hz = d[i]; s.widthHz = (float)d[i + 1]; s.levelDb = (float)d[i + 2];
            s.manual = s.factory = true;
            lines.push_back(s);
        }
    }
    E().spurs.setFactory(lines);
}
// The factory table for placing the stick centre: fixed [hz, dB above noise, ...], moving [Hz from the centre, ...]
JNIEXPORT void JNICALL FN(setFactoryTable)(JNIEnv* env, jobject, jdoubleArray fixed, jdoubleArray tuning) {
    std::vector<std::pair<double, float>> f;
    std::vector<double> t;
    if (fixed) {
        jsize n = env->GetArrayLength(fixed);
        std::vector<jdouble> d((size_t)n);
        env->GetDoubleArrayRegion(fixed, 0, n, d.data());
        for (jsize i = 0; i + 1 < n; i += 2) if (std::isfinite(d[i]) && std::isfinite(d[i + 1])) f.push_back({d[i], (float)d[i + 1]});
    }
    if (tuning) {
        jsize n = env->GetArrayLength(tuning);
        std::vector<jdouble> d((size_t)n);
        env->GetDoubleArrayRegion(tuning, 0, n, d.data());
        for (jdouble x : d) if (std::isfinite(x)) t.push_back(x);
    }
    E().setFactoryTable(std::move(f), std::move(t));
}
// Factory calibration: start (the engine must be in MODE_CAL), tune to a centre, window done, windows so far
JNIEXPORT void JNICALL FN(calStart)(JNIEnv*, jobject) { E().cal.start(AnalogRx::kInputRate); }
JNIEXPORT jboolean JNICALL FN(calTune)(JNIEnv*, jobject, jlong hz) { return E().calTune(hz); }
JNIEXPORT jboolean JNICALL FN(calWindowDone)(JNIEnv*, jobject) { return E().cal.windowDone(); }
JNIEXPORT jdouble JNICALL FN(calStep)(JNIEnv*, jobject) { return FactoryCal::step(AnalogRx::kInputRate); }
// The result: [windows, wide windows, unstable, noise floor dBFS, antenna suspect (0/1), then per line
// hz, width Hz, level dBFS, dB above noise, kind (0 fixed, 1 moves with the tuning), seen, looked]
JNIEXPORT jdoubleArray JNICALL FN(calFinish)(JNIEnv* env, jobject) {
    FactoryCal::Result r = E().cal.finish();
    std::vector<jdouble> v = {(jdouble)r.windows, (jdouble)r.wideWindows, (jdouble)r.unstable, r.floorDb, r.antennaSuspect ? 1.0 : 0.0};
    for (auto& l : r.lines) {
        v.push_back(l.hz); v.push_back(l.widthHz); v.push_back(l.levelDb); v.push_back(l.promDb);
        v.push_back(l.kind); v.push_back(l.seen); v.push_back(l.looked);
    }
    jdoubleArray a = env->NewDoubleArray((jsize)v.size());
    if (!a) return nullptr;
    env->SetDoubleArrayRegion(a, 0, (jsize)v.size(), v.data());
    return a;
}
JNIEXPORT jboolean JNICALL FN(squelchOpen)(JNIEnv*, jobject) { return E().analog.squelchOpen(); }
// AIS frames: records of [channel u8][level dB i8][length u16 LE][payload]
JNIEXPORT jbyteArray JNICALL FN(aisPoll)(JNIEnv* env, jobject) {
    std::vector<uint8_t> o;
    for (auto& f : E().ais.poll()) {
        o.push_back((uint8_t)f.channel);
        o.push_back((uint8_t)(int8_t)std::clamp((int)f.levelDb, -127, 127));
        o.push_back((uint8_t)(f.bytes.size() & 0xFF));
        o.push_back((uint8_t)(f.bytes.size() >> 8));
        o.insert(o.end(), f.bytes.begin(), f.bytes.end());
    }
    jbyteArray a = env->NewByteArray((jsize)o.size());
    if (!a) return nullptr;  // out of memory: exception pending in Java
    if (!o.empty()) env->SetByteArrayRegion(a, 0, (jsize)o.size(), (const jbyte*)o.data());
    return a;
}
JNIEXPORT void JNICALL FN(acarsSetChannels)(JNIEnv* env, jobject, jlong center, jlongArray freqs) {
    jsize n = env->GetArrayLength(freqs);
    std::vector<jlong> f((size_t)n);
    if (n) env->GetLongArrayRegion(freqs, 0, n, f.data());
    E().acars.setChannels(center, std::vector<int64_t>(f.begin(), f.end()));
    E().refreshTunerFilter();  // the filter covers the channels
}
// ACARS messages: records of [freq i64 LE][level dB i8][parity errors u8][more u8][len u16 LE][text]
JNIEXPORT jbyteArray JNICALL FN(acarsPoll)(JNIEnv* env, jobject) {
    std::vector<uint8_t> o;
    for (auto& m : E().acars.poll()) {
        for (int i = 0; i < 8; i++) o.push_back((uint8_t)((uint64_t)m.freq >> (8 * i)));
        o.push_back((uint8_t)(int8_t)std::clamp((int)m.levelDb, -127, 127));
        o.push_back((uint8_t)std::min(m.parityErrors, 255));
        o.push_back(m.more ? 1 : 0);
        o.push_back((uint8_t)(m.bytes.size() & 0xFF));
        o.push_back((uint8_t)(m.bytes.size() >> 8));
        o.insert(o.end(), m.bytes.begin(), m.bytes.end());
    }
    jbyteArray a = env->NewByteArray((jsize)o.size());
    if (!a) return nullptr;  // out of memory: exception pending in Java
    if (!o.empty()) env->SetByteArrayRegion(a, 0, (jsize)o.size(), (const jbyte*)o.data());
    return a;
}
JNIEXPORT jfloatArray JNICALL FN(acarsLevels)(JNIEnv* env, jobject) {
    auto v = E().acars.levels();
    jfloatArray a = env->NewFloatArray((jsize)v.size());
    if (!a) return nullptr;  // out of memory: exception pending in Java
    if (!v.empty()) env->SetFloatArrayRegion(a, 0, (jsize)v.size(), v.data());
    return a;
}
// RDS state as one string, fields separated by 0x1F: synced, quality, pi, pty, tp, ta, ps, rt, ct, af...
JNIEXPORT jstring JNICALL FN(rdsInfo)(JNIEnv* env, jobject) {
    auto i = E().analog.rdsInfo();
    std::string s = std::to_string(i.synced ? 1 : 0) + "\x1f" + std::to_string(i.quality) + "\x1f" +
                    std::to_string(i.pi) + "\x1f" + std::to_string(i.pty) + "\x1f" + (i.tp ? "1" : "0") + "\x1f" +
                    (i.ta ? "1" : "0") + "\x1f" + field(i.ps, "") + "\x1f" + field(i.rt, "") + "\x1f" + field(i.ct, "") + "\x1f";
    for (int k = 0; k < i.afCount; k++) s += (k ? "," : "") + std::to_string(i.af[k]);
    s += "\x1f" + field(i.rtPartial, "") + "\x1f" + std::to_string(i.blocks) + "\x1f" + std::to_string(i.goodBlocks);
    return javaString(env, s);
}

JNIEXPORT void JNICALL FN(setAudioTap)(JNIEnv*, jobject, jboolean on) { E().analog.setAudioTap(on); }
JNIEXPORT void JNICALL FN(setAudioTapRaw)(JNIEnv*, jobject, jboolean on) { E().analog.setAudioTapRaw(on); }

JNIEXPORT jint JNICALL FN(readAudioTap)(JNIEnv* env, jobject, jfloatArray out) {
    jsize len = env->GetArrayLength(out);
    std::vector<float> tmp((size_t)len);
    size_t n = E().analog.readAudioTap(tmp.data(), tmp.size());
    if (n) env->SetFloatArrayRegion(out, 0, (jsize)n, tmp.data());
    return (jint)n;
}

// ---- FT8 / FT4 / WSPR / JS8 / Q65 / MSK144 / FST4 / FST4W on the audio tap
static Ft8Rx g_ft8;  // fed from the audio tap of the analog receiver; the engine does not know it
JNIEXPORT void JNICALL FN(ft8Start)(JNIEnv*, jobject, jint mode, jint periodS) { g_ft8.start(mode, periodS); }
/** Moves what the audio tap holds into the time slot of [utcMs] (the clock now); true: a slot waits for ft8Decode. */
JNIEXPORT jboolean JNICALL FN(ft8Pump)(JNIEnv*, jobject, jlong utcMs) {
    // Usually one caller, the pump loop; but a restarted pump may overlap the old one for a moment
    // (Kotlin cancels the old job without waiting), so the shared buffer is taken under a lock.
    static std::mutex m;
    static std::vector<float> buf(AnalogRx::kAudioRate);
    std::lock_guard<std::mutex> l(m);
    size_t n = 0, got;
    // all of it in one block: the clock belongs to its last sample
    while ((got = E().analog.readAudioTap(buf.data() + n, buf.size() - n)) > 0) {
        n += got;
        if (n == buf.size()) buf.resize(2 * n);
    }
    return n > 0 && g_ft8.feed(buf.data(), n, utcMs);
}
/** Decodes the finished slot (takes a while: worker thread). "slotStartMs" or "" when none waits, then one line per message: snr|dt|freq|text (JS8: snr|dt|freq|speed|slotStartMs|bits|frame) (Q65: snr|dt|freq|slots averaged|text) */
JNIEXPORT jstring JNICALL FN(ft8Decode)(JNIEnv* env, jobject) {
    std::vector<Ft8Rx::Message> msgs;
    const int64_t start = g_ft8.decode(msgs);
    if (start < 0) return javaString(env, "");
    std::string s = std::to_string(start) + "\n";
    char line[96];
    for (const auto& m : msgs) {
        snprintf(line, sizeof line, "%d|%.1f|%.0f|%s\n", m.snr, m.dt, m.freq, m.text.c_str());
        s += line;
    }
    return javaString(env, s);
}

JNIEXPORT jint JNICALL FN(peekSpectrum)(JNIEnv* env, jobject, jfloatArray out) {
    float tmp[Spectrum::N];
    uint32_t id = E().spectrum.peek(tmp);
    env->SetFloatArrayRegion(out, 0, std::min<jsize>(env->GetArrayLength(out), Spectrum::N), tmp);
    return (jint)id;
}

JNIEXPORT jboolean JNICALL FN(getSpectrum)(JNIEnv* env, jobject, jfloatArray out) {
    float tmp[Spectrum::N];
    bool fresh = E().spectrum.get(tmp);
    jsize len = std::min<jsize>(env->GetArrayLength(out), Spectrum::N);
    env->SetFloatArrayRegion(out, 0, len, tmp);
    return fresh;
}

JNIEXPORT jlong JNICALL FN(spectrumCenter)(JNIEnv*, jobject) { return (jlong)E().spectrum.lastCenter(); }

// The searches' spectrum (search_spectrum.h): one dwell from the next samples after any retune
JNIEXPORT jint JNICALL FN(searchSpectrumBegin)(JNIEnv*, jobject, jint dwellMs) {
    return (jint)E().searchSpectrum.begin(dwellMs);
}

JNIEXPORT jint JNICALL FN(searchSpectrumRead)(JNIEnv* env, jobject, jint id, jfloatArray mean, jfloatArray max) {
    if (env->GetArrayLength(mean) < SearchSpectrum::N || env->GetArrayLength(max) < SearchSpectrum::N) return -1;
    std::vector<float> m(SearchSpectrum::N), x(SearchSpectrum::N);
    const int r = E().searchSpectrum.read((uint32_t)id, m.data(), x.data());
    if (r == 1) {
        env->SetFloatArrayRegion(mean, 0, SearchSpectrum::N, m.data());
        env->SetFloatArrayRegion(max, 0, SearchSpectrum::N, x.data());
    }
    return r;
}

// ---- DAB
JNIEXPORT void JNICALL FN(dabTune)(JNIEnv*, jobject, jlong hz, jboolean scan) {
    E().setHwFrequency(hz);
    E().dab.restart(scan);
}
JNIEXPORT jboolean JNICALL FN(dabPlay)(JNIEnv*, jobject, jint sid) { return E().dab.play((uint32_t)sid); }
JNIEXPORT void JNICALL FN(dabStopAudio)(JNIEnv*, jobject) { E().dab.stopAudio(); }
JNIEXPORT jbyteArray JNICALL FN(dabState)(JNIEnv* env, jobject) {
    // returned as UTF-8 bytes: NewStringUTF rejects 4-byte sequences (emojis in DLS)
    std::string s = E().dab.stateJson();
    jbyteArray a = env->NewByteArray((jsize)s.size());
    if (!a) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(a, 0, (jsize)s.size(), reinterpret_cast<const jbyte*>(s.data()));
    return a;
}
JNIEXPORT jbyteArray JNICALL FN(dabSlide)(JNIEnv* env, jobject) {
    int id = 0;
    auto d = E().dab.slide(&id);
    jbyteArray a = env->NewByteArray((jsize)d.size());
    if (!a) return nullptr;  // out of memory: exception pending in Java
    env->SetByteArrayRegion(a, 0, (jsize)d.size(), reinterpret_cast<const jbyte*>(d.data()));
    return a;
}

// ---- raw sample FIFO (rtl_433 / dump1090) and PCM tap (multimon-ng)
JNIEXPORT void JNICALL FN(rawSetFifo)(JNIEnv* env, jobject, jstring path) {
    if (!path) E().raw.fifo.close();
    else E().raw.fifo.setPath(jstr(env, path));
}
JNIEXPORT void JNICALL FN(setPcmTap)(JNIEnv* env, jobject, jstring path) { E().analog.setPcmTap(jstr(env, path)); }
// the same tap into several FIFOs (tone signalling: one multimon-ng per tone set); empty stops
JNIEXPORT void JNICALL FN(setPcmTaps)(JNIEnv* env, jobject, jobjectArray fifos) {
    std::vector<std::string> p;
    const jsize m = fifos ? env->GetArrayLength(fifos) : 0;
    for (jsize i = 0; i < m; i++) {
        auto s = (jstring)env->GetObjectArrayElement(fifos, i);
        p.push_back(jstr(env, s));
        env->DeleteLocalRef(s);
    }
    E().analog.setPcmTaps(p);
}
// Pager wideband: channels (Hz) with one FIFO each; empty arrays stop
JNIEXPORT void JNICALL FN(setPagerChannels)(JNIEnv* env, jobject, jlongArray hz, jobjectArray fifos) {
    std::vector<int64_t> f;
    std::vector<std::string> p;
    const jsize n = hz ? env->GetArrayLength(hz) : 0;
    if (n > 0) {
        f.resize(n);
        env->GetLongArrayRegion(hz, 0, n, reinterpret_cast<jlong*>(f.data()));
    }
    const jsize m = fifos ? env->GetArrayLength(fifos) : 0;
    for (jsize i = 0; i < m; i++) {
        auto s = (jstring)env->GetObjectArrayElement(fifos, i);
        p.push_back(jstr(env, s));
        env->DeleteLocalRef(s);
    }
    E().setPagerChannels(f, p);
}
JNIEXPORT jfloatArray JNICALL FN(pagerLevels)(JNIEnv* env, jobject) {
    auto v = E().analog.multi.levels();
    jfloatArray a = env->NewFloatArray((jsize)v.size());
    if (!a) return nullptr;  // out of memory: exception pending in Java
    if (!v.empty()) env->SetFloatArrayRegion(a, 0, (jsize)v.size(), v.data());
    return a;
}
JNIEXPORT void JNICALL FN(setAudioMuted)(JNIEnv*, jobject, jboolean m) { E().analog.setAudioMuted(m); }
JNIEXPORT void JNICALL FN(setCallSquelch)(JNIEnv*, jobject, jboolean c) { E().analog.setCallSquelch(c); }

}  // extern "C"
