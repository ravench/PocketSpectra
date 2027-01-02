// SPDX-License-Identifier: GPL-2.0-or-later
// Software decoders of a television programme's streams, see ts_decode.h.
#include "ts_decode.h"
#include <algorithm>
#include <cmath>
#include <cstring>
extern "C" {
#include "mpeg2.h"
#include "neaacdec.h"
}
#include "mpg123.h"

TsAudio::TsAudio() = default;
TsAudio::~TsAudio() { reset(); }

void TsAudio::reset() {
    if (mp_) { mpg123_close((mpg123_handle*)mp_); mpg123_delete((mpg123_handle*)mp_); mp_ = nullptr; }
    if (faad_) { NeAACDecClose(faad_); faad_ = nullptr; }
    buf_.clear(); asc_.clear();
    codec_ = None; rate_ = channels_ = 0; errors_ = 0; flex_ = -1;
}

void TsAudio::feed(int codec, const uint8_t* p, size_t n) {
    if (codec != codec_) { reset(); codec_ = codec; }
    switch (codec) {
        case MpegAudio: mpeg(p, n); break;
        case AacAdts: case AacLatm:
            buf_.insert(buf_.end(), p, p + n);
            if (codec == AacAdts) adts(); else latm();
            if (buf_.size() > 65536) buf_.clear();
            break;
        default: break;
    }
}

void TsAudio::mpeg(const uint8_t* p, size_t n) {
    auto* m = (mpg123_handle*)mp_;
    if (!m) {
        int err = 0;
        mpg123_init();  // each time: DAB's decoder ends the library when it closes
        m = mpg123_new(nullptr, &err);
        if (!m) return;
        mp_ = m;
        mpg123_format_none(m);
        for (long r : {16000L, 22050L, 24000L, 32000L, 44100L, 48000L}) mpg123_format(m, r, MPG123_MONO | MPG123_STEREO, MPG123_ENC_FLOAT_32);
        mpg123_param(m, MPG123_RESYNC_LIMIT, -1, 0);
        mpg123_param(m, MPG123_ADD_FLAGS, MPG123_QUIET, 0);
        mpg123_open_feed(m);
    }
    if (mpg123_feed(m, p, n) != MPG123_OK) { errors_++; return; }
    for (int guard = 0; guard < 200; guard++) {
        unsigned char* out = nullptr;
        size_t bytes = 0;
        off_t num = 0;
        const int r = mpg123_decode_frame(m, &num, &out, &bytes);
        if (r == MPG123_NEW_FORMAT) {
            long rate = 0;
            int ch = 0, enc = 0;
            mpg123_getformat(m, &rate, &ch, &enc);
            rate_ = (int)rate; channels_ = ch;
            continue;
        }
        if (r != MPG123_OK) { if (r != MPG123_NEED_MORE) errors_++; break; }
        if (!bytes || !rate_ || channels_ < 1) continue;
        const float* f = (const float*)out;
        const size_t k = bytes / sizeof(float) / (size_t)channels_;
        if (channels_ == 1) {
            pcm_.resize(2 * k);
            for (size_t i = 0; i < k; i++) pcm_[2 * i] = pcm_[2 * i + 1] = f[i];
            f = pcm_.data();
        }
        if (onPcm) onPcm(f, k, rate_);
    }
}

bool TsAudio::config(const uint8_t* asc, size_t n) {
    if (faad_ && asc_.size() == n && !memcmp(asc_.data(), asc, n)) return true;
    if (faad_) { NeAACDecClose(faad_); faad_ = nullptr; }
    asc_.assign(asc, asc + n);
    faad_ = NeAACDecOpen();
    if (!faad_) return false;
    NeAACDecConfigurationPtr c = NeAACDecGetCurrentConfiguration(faad_);
    c->outputFormat = FAAD_FMT_FLOAT;
    c->downMatrix = 1;  // 5.1 to two channels
    c->dontUpSampleImplicitSBR = 0;
    NeAACDecSetConfiguration(faad_, c);
    unsigned long sr = 0;
    unsigned char ch = 0;
    if (NeAACDecInit2(faad_, asc_.data(), asc_.size(), &sr, &ch) != 0) { NeAACDecClose(faad_); faad_ = nullptr; asc_.clear(); errors_++; return false; }
    return true;
}

void TsAudio::aac(const uint8_t* p, size_t n) {
    // faad2 reads a little ahead of the frame
    std::vector<uint8_t> t(n + 64, 0);
    memcpy(t.data(), p, n);
    NeAACDecFrameInfo i;
    const float* f = (const float*)NeAACDecDecode(faad_, &i, t.data(), n);
    if (i.error || !f || !i.samples || !i.channels) { if (i.error) errors_++; return; }
    rate_ = (int)i.samplerate; channels_ = i.channels;
    const size_t k = i.samples / i.channels;
    pcm_.resize(2 * k);
    for (size_t j = 0; j < k; j++) { pcm_[2 * j] = f[j * i.channels]; pcm_[2 * j + 1] = f[j * i.channels + (i.channels > 1 ? 1 : 0)]; }
    if (onPcm) onPcm(pcm_.data(), k, rate_);
}

void TsAudio::adts() {
    size_t at = 0;
    while (at + 9 <= buf_.size()) {
        const uint8_t* h = &buf_[at];
        const size_t len = (size_t)(h[3] & 3) << 11 | (size_t)h[4] << 3 | h[5] >> 5;
        const size_t head = h[1] & 1 ? 7 : 9;
        const int sf = h[2] >> 2 & 15;
        if (h[0] != 0xff || (h[1] & 0xf6) != 0xf0 || len <= head || sf > 12 || (h[6] & 3)) { at++; continue; }
        if (at + len > buf_.size()) break;
        // a second sync word behind it, when it is there already, tells a frame from chance
        if (at + len + 1 < buf_.size() && (buf_[at + len] != 0xff || (buf_[at + len + 1] & 0xf6) != 0xf0)) { at++; continue; }
        const int type = (h[2] >> 6) + 1, ch = (h[2] & 1) << 2 | h[3] >> 6;
        const uint8_t asc[2] = {(uint8_t)(type << 3 | sf >> 1), (uint8_t)((sf & 1) << 7 | ch << 3)};
        if (config(asc, 2)) aac(h + head, len - head);
        at += len;
    }
    buf_.erase(buf_.begin(), buf_.begin() + (long)std::min(at, buf_.size()));
}

namespace {
struct Bits {
    const uint8_t* p; size_t n, at = 0;
    unsigned get(int k) { unsigned v = 0; while (k--) { v = v << 1 | (at < n * 8 ? p[at / 8] >> (7 - at % 8) & 1u : 0u); at++; } return v; }
    bool over() const { return at > n * 8; }
};
}  // namespace

// LOAS/LATM (ISO/IEC 14496-3, 1.7): one programme and layer, as DVB uses it
void TsAudio::latm() {
    size_t at = 0;
    while (at + 3 <= buf_.size()) {
        const uint8_t* h = &buf_[at];
        if (h[0] != 0x56 || (h[1] & 0xe0) != 0xe0) { at++; continue; }
        const size_t len = (size_t)(h[1] & 0x1f) << 8 | h[2];
        if (at + 3 + len > buf_.size()) break;
        Bits b{h + 3, len};
        bool ok = true;
        if (!b.get(1)) {  // a new StreamMuxConfig
            flex_ = -1;
            const unsigned ver = b.get(1);
            if (ver && b.get(1)) ok = false;
            auto value = [&] { const int k = (int)b.get(2); unsigned v = 0; for (int i = 0; i <= k; i++) v = v << 8 | b.get(8); return v; };
            if (ok) {
                if (ver) value();
                b.get(1);  // all streams same framing
                if (b.get(6) || b.get(4) || b.get(3)) ok = false;
            }
            if (ok) {
                const unsigned ascLen = ver ? value() : 0;
                const size_t from = b.at;
                Bits c = b;
                unsigned type = c.get(5);
                if (type == 31) type = 32 + c.get(6);
                if (c.get(4) == 15) c.get(24);
                c.get(4);
                bool sbr = type == 5 || type == 29;
                if (sbr) { if (c.get(4) == 15) c.get(24); type = c.get(5); if (type == 22) c.get(4); }
                if (type != 2 && type != 1 && type != 4) ok = false;
                c.get(1);                       // frame length
                if (c.get(1)) c.get(14);        // depends on core coder
                if (c.get(1)) ok = false;       // extension: error resilient types only
                const size_t bits = ver ? ascLen : c.at - from;
                if (ok && bits <= 512) {
                    std::vector<uint8_t> asc((bits + 7) / 8, 0);
                    for (size_t i = 0; i < bits; i++) if (b.get(1)) asc[i / 8] |= (uint8_t)(0x80 >> i % 8);
                    ok = config(asc.data(), asc.size());
                    if (b.get(3) == 0) { b.get(8); flex_ = 0; } else ok = false;
                    if (b.get(1)) {  // other data
                        if (ver) value(); else for (unsigned more = 1; more && !b.over();) { more = b.get(1); b.get(8); }
                    }
                    if (b.get(1)) b.get(8);  // CRC
                } else ok = false;
            }
        }
        if (ok && flex_ == 0 && faad_) {
            size_t bytes = 0;
            unsigned v;
            do { v = b.get(8); bytes += v; } while (v == 255 && !b.over());
            if (bytes && b.at + 8 * bytes <= len * 8) {
                std::vector<uint8_t> f(bytes);
                for (auto& x : f) x = (uint8_t)b.get(8);
                aac(f.data(), bytes);
            } else errors_++;
        }
        at += 3 + len;
    }
    buf_.erase(buf_.begin(), buf_.begin() + (long)std::min(at, buf_.size()));
}

// ---------------------------------------------------------------- video

Mpeg2Video::~Mpeg2Video() { reset(); }

void Mpeg2Video::reset() {
    std::lock_guard<std::mutex> l(mtx_);
    if (dec_) mpeg2_close(dec_);
    dec_ = nullptr;
    q_.clear();
    size_ = Size();
    last_ = -1;
}

void Mpeg2Video::feed(const uint8_t* p, size_t n, int64_t pts) {
    std::lock_guard<std::mutex> l(mtx_);
    if (!dec_ && !(dec_ = mpeg2_init())) return;
    if (pts >= 0) mpeg2_tag_picture(dec_, (uint32_t)pts, (uint32_t)(pts >> 32) + 1);
    std::vector<uint8_t> b(p, p + n);
    mpeg2_buffer(dec_, b.data(), b.data() + n);
    const mpeg2_info_t* i = mpeg2_info(dec_);
    for (;;) {
        const mpeg2_state_t s = mpeg2_parse(dec_);
        if (s == STATE_BUFFER) break;
        if (s == STATE_SEQUENCE && i->sequence) {
            const auto* q = i->sequence;
            unsigned pw = q->pixel_width, ph = q->pixel_height;
            size_ = {(int)q->picture_width, (int)q->picture_height, (int)std::max(1u, pw), (int)std::max(1u, ph)};
            step_ = q->frame_period ? q->frame_period / 300 : 3600;  // 27 MHz to 90 kHz
        } else if (s == STATE_SLICE || s == STATE_END || s == STATE_INVALID_END) {
            if (i->display_fbuf && i->display_picture && i->sequence) show(i);
        }
    }
}

void Mpeg2Video::show(const mpeg2_info_t* i) {
    const auto* q = i->sequence;
    const auto* d = i->display_picture;
    int64_t pts = d->flags & PIC_FLAG_TAGS && d->tag2 ? (int64_t)(d->tag2 - 1) << 32 | d->tag : last_ < 0 ? -1 : last_ + step_;
    last_ = pts;
    if (d->flags & PIC_FLAG_SKIP) return;
    Pic p;
    p.s = size_;
    p.pts = pts;
    p.cw = (int)(q->chroma_width * q->picture_width / std::max(1u, q->width));
    p.ch = (int)((q->picture_height * q->chroma_height + q->height - 1) / std::max(1u, q->height));
    p.yuv.resize((size_t)(p.s.w * p.s.h + 2 * p.cw * p.ch));
    uint8_t* o = p.yuv.data();
    for (int y = 0; y < p.s.h; y++, o += p.s.w) memcpy(o, i->display_fbuf->buf[0] + (size_t)y * q->width, (size_t)p.s.w);
    for (int c = 1; c < 3; c++) for (int y = 0; y < p.ch; y++, o += p.cw) memcpy(o, i->display_fbuf->buf[c] + (size_t)y * q->chroma_width, (size_t)p.cw);
    q_.push_back(std::move(p));
    if (q_.size() > 20) q_.pop_front();
}

Mpeg2Video::Size Mpeg2Video::size() const { std::lock_guard<std::mutex> l(mtx_); return size_; }
size_t Mpeg2Video::waiting() const { std::lock_guard<std::mutex> l(mtx_); return q_.size(); }

bool Mpeg2Video::picture(int64_t now, std::vector<uint32_t>& argb, Size* s, int64_t* pts) {
    Pic p;
    {
        std::lock_guard<std::mutex> l(mtx_);
        bool any = false;
        while (!q_.empty() && (q_.front().pts < 0 || q_.front().pts <= now)) { p = std::move(q_.front()); q_.pop_front(); any = true; }
        if (!any) return false;
    }
    const int w = p.s.w, h = p.s.h;
    argb.resize((size_t)(w * h));
    // BT.709 for HD, BT.601 below, both 16..235; 14 bits of fraction
    const bool hd = h > 576;
    const int kr = hd ? 29372 : 26149, kg1 = hd ? 3494 : 6419, kg2 = hd ? 8731 : 13320, kb = hd ? 34610 : 33050, ky = 19077;
    const uint8_t *Y = p.yuv.data(), *U = Y + (size_t)(w * h), *V = U + (size_t)(p.cw * p.ch);
    auto c8 = [](int v) { return (uint32_t)(v < 0 ? 0 : v > 255 ? 255 : v); };
    const int hs = p.cw >= w ? 0 : 1, vs = p.ch >= h ? 0 : 1;
    for (int y = 0; y < h; y++) {
        const uint8_t *ly = Y + (size_t)(y * w), *lu = U + (size_t)(std::min(y >> vs, p.ch - 1) * p.cw), *lv = V + (size_t)(std::min(y >> vs, p.ch - 1) * p.cw);
        uint32_t* o = &argb[(size_t)(y * w)];
        for (int x = 0; x < w; x++) {
            const int c = std::min(x >> hs, p.cw - 1), l = (ly[x] - 16) * ky + 8192, u = lu[c] - 128, v = lv[c] - 128;
            o[x] = 0xff000000u | c8((l + kr * v) >> 14) << 16 | c8((l - kg1 * u - kg2 * v) >> 14) << 8 | c8((l + kb * u) >> 14);
        }
    }
    if (s) *s = p.s;
    if (pts) *pts = p.pts;
    return true;
}
