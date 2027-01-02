// SPDX-License-Identifier: GPL-2.0-or-later
// Transport stream demultiplexer, see ts_demux.h.
#include "ts_demux.h"
#include <algorithm>
#include <cstring>

const char* TsDemux::codecName(int c) {
    switch (c) {
        case Mpeg1Video: return "MPEG-1";
        case Mpeg2Video: return "MPEG-2";
        case Mpeg4Video: return "MPEG-4";
        case H264: return "H.264";
        case H265: return "H.265";
        case H266: return "H.266";
        case MpegAudio: return "MPEG Audio";
        case AacAdts: case AacLatm: return "AAC";
        case Ac3: return "AC-3";
        case Eac3: return "E-AC-3";
        case Opus: return "Opus";
        case Dts: return "DTS";
        default: return "";
    }
}

void TsDemux::reset() {
    pids_.clear(); services_.clear(); names_.clear(); seen_.clear(); network_.clear();
    cur_ = 0; vPid_ = aPid_ = -1; vCodec_ = aCodec_ = None;
    v_ = Asm(); a_ = Asm();
    lastT_ = -1;
    packets_ = gaps_ = scrambled_ = 0; scrRun_ = 0;
}

uint32_t TsDemux::crc32(const uint8_t* p, size_t n) {
    uint32_t c = 0xffffffffu;
    while (n--) {
        c ^= (uint32_t)*p++ << 24;
        for (int i = 0; i < 8; i++) c = c & 0x80000000u ? c << 1 ^ 0x04c11db7u : c << 1;
    }
    return c;
}

void TsDemux::packet(const uint8_t* p) {
    if (p[0] != 0x47) return;
    packets_++;
    if (p[1] & 0x80) return;  // the receiver could not correct it
    const int pid = (p[1] & 0x1f) << 8 | p[2];
    if (pid == 0x1fff) return;
    const bool start = p[1] & 0x40;
    const int scr = p[3] >> 6, af = p[3] >> 4 & 3, cc = p[3] & 15;
    const bool psi = pid < 0x20 || std::any_of(services_.begin(), services_.end(), [&](const auto& s) { return s.second.pmtPid == pid; });
    const bool vid = pid == vPid_, aud = pid == aPid_;
    if (!psi && !vid && !aud) return;
    size_t at = 4;
    bool jump = false;
    if (af & 2) {
        const size_t len = p[4];
        if (len > 183) return;
        jump = len > 0 && p[5] & 0x80;  // announced discontinuity
        at += 1 + len;
    }
    if (!(af & 1) || at >= 188) return;
    Pid& s = pids_[pid];
    if (s.cc >= 0 && !jump) {
        if (cc == s.cc) return;  // sent twice
        if (cc != ((s.cc + 1) & 15)) {
            gaps_++;
            s.secOn = false;
            if (vid) v_.pes.damaged = true;
            if (aud) a_.pes.damaged = true;
        }
    }
    s.cc = cc;
    if (psi) { if (!scr) sections(pid, s, p + at, 188 - at, start); return; }
    if (scr) {
        scrambled_++;
        if (scrRun_ < 100 && ++scrRun_ == 50) { services_[cur_].scrambled = true; choose(); }
        (vid ? v_ : a_).on = false;
        return;
    }
    if (scrRun_ > 0) scrRun_--;
    if (vid) pes(v_, vCodec_, true, p + at, 188 - at, start); else pes(a_, aCodec_, false, p + at, 188 - at, start);
}

// ---------------------------------------------------------------- tables

void TsDemux::sections(int pid, Pid& s, const uint8_t* p, size_t n, bool start) {
    auto take = [&](const uint8_t* q, size_t k) {
        s.sec.insert(s.sec.end(), q, q + k);
        while (s.sec.size() >= 3) {
            if (s.sec[0] == 0xff) { s.sec.clear(); s.secOn = false; return; }  // stuffing
            const size_t len = 3 + ((size_t)(s.sec[1] & 15) << 8 | s.sec[2]);
            if (s.sec.size() < len) return;
            section(pid, s.sec.data(), len);
            s.sec.erase(s.sec.begin(), s.sec.begin() + (long)len);
        }
    };
    if (start) {
        const size_t ptr = p[0];
        if (ptr + 1 > n) return;
        if (s.secOn) take(p + 1, ptr);
        s.sec.clear();
        s.secOn = true;
        take(p + 1 + ptr, n - 1 - ptr);
    } else if (s.secOn) take(p, n);
}

void TsDemux::section(int pid, const uint8_t* p, size_t n) {
    if (n < 12 || !(p[1] & 0x80) || crc32(p, n)) return;
    if (!(p[5] & 1)) return;  // not valid yet
    const int table = p[0], ext = p[3] << 8 | p[4];
    // the same section over and over: once is enough
    const uint32_t crc = (uint32_t)p[n - 4] << 24 | (uint32_t)p[n - 3] << 16 | (uint32_t)p[n - 2] << 8 | p[n - 1];
    uint32_t& last = seen_[pid << 16 | table << 8 | (p[6] ^ (ext & 0xff))];
    if (last == crc) return;
    last = crc;
    const uint8_t* q = p + 8;
    const size_t k = n - 12;
    if (pid == 0 && table == 0) pat(q, k);
    else if (pid == 0x11 && table == 0x42) sdt(q, k);
    else if (pid == 0x10 && table == 0x40) nit(q, k);
    else if (table == 2) {
        const auto s = services_.find(ext);
        if (s != services_.end() && s->second.pmtPid == pid) pmt(s->second, q, k);
    }
}

void TsDemux::pat(const uint8_t* p, size_t n) {
    std::map<int, Service> now;
    for (size_t i = 0; i + 4 <= n; i += 4) {
        const int id = p[i] << 8 | p[i + 1], pid = (p[i + 2] & 0x1f) << 8 | p[i + 3];
        if (!id) continue;
        const auto o = services_.find(id);
        Service s = o != services_.end() ? o->second : Service();
        if (s.pmtPid != pid) { s = Service(); s.id = id; s.pmtPid = pid; }
        const auto nm = names_.find(id);
        if (nm != names_.end()) { s.name = nm->second.first; s.provider = nm->second.second; }
        now[id] = s;
    }
    services_.swap(now);
    // the PMTs are read again: another programme may use the same place
    for (auto i = seen_.begin(); i != seen_.end();) i = (i->first >> 8 & 0xff) == 2 ? seen_.erase(i) : std::next(i);
    choose();
}

void TsDemux::pmt(Service& s, const uint8_t* p, size_t n) {
    if (n < 4) return;
    s.pcrPid = (p[0] & 0x1f) << 8 | p[1];
    const size_t info = (size_t)(p[2] & 15) << 8 | p[3];
    s.streams.clear();
    s.scrambled = false;
    auto descriptors = [&](const uint8_t* d, size_t len, Stream* st) {
        for (size_t i = 0; i + 2 <= len;) {
            const int tag = d[i], l = d[i + 1];
            const uint8_t* b = d + i + 2;
            if (i + 2 + (size_t)l > len) break;
            if (tag == 9) s.scrambled = true;
            if (st) {
                if (tag == 0x0a && l >= 3) st->lang.assign((const char*)b, 3);
                if (st->codec == 6) {
                    if (tag == 0x6a) st->codec = Ac3;
                    else if (tag == 0x7a) st->codec = Eac3;
                    else if (tag == 0x7b) st->codec = Dts;
                    else if (tag == 0x7c) st->codec = AacLatm;
                    else if (tag == 5 && l >= 4) {
                        if (!memcmp(b, "HEVC", 4)) st->codec = H265;
                        else if (!memcmp(b, "Opus", 4)) st->codec = Opus;
                        else if (!memcmp(b, "AC-3", 4)) st->codec = Ac3;
                        else if (!memcmp(b, "VVC ", 4)) st->codec = H266;
                    }
                }
            }
            i += 2 + (size_t)l;
        }
    };
    if (4 + info > n) return;
    descriptors(p + 4, info, nullptr);
    for (size_t i = 4 + info; i + 5 <= n;) {
        Stream st;
        st.codec = p[i];
        st.pid = (p[i + 1] & 0x1f) << 8 | p[i + 2];
        const size_t len = (size_t)(p[i + 3] & 15) << 8 | p[i + 4];
        if (i + 5 + len > n) break;
        if (st.codec == 4) st.codec = MpegAudio;
        descriptors(p + i + 5, len, &st);
        if (!isVideo(st.codec) && !isAudio(st.codec)) st.codec = Other;
        s.streams.push_back(st);
        i += 5 + len;
    }
    s.pmt = true;
    choose();
}

void TsDemux::sdt(const uint8_t* p, size_t n) {
    for (size_t i = 3; i + 5 <= n;) {
        const int id = p[i] << 8 | p[i + 1];
        const size_t len = (size_t)(p[i + 3] & 15) << 8 | p[i + 4];
        if (i + 5 + len > n) break;
        for (size_t k = i + 5; k + 2 <= i + 5 + len;) {
            const size_t l = p[k + 1];
            if (k + 2 + l > i + 5 + len) break;
            if (p[k] == 0x48 && l >= 3) {
                const uint8_t* d = p + k + 2;
                const size_t pl = d[1];
                if (2 + pl < l) {
                    const size_t nl = std::min<size_t>(d[2 + pl], l - 3 - pl);
                    names_[id] = {text(d + 3 + pl, nl), text(d + 2, pl)};
                    const auto s = services_.find(id);
                    if (s != services_.end()) { s->second.name = names_[id].first; s->second.provider = names_[id].second; }
                }
            }
            k += 2 + l;
        }
        i += 5 + len;
    }
}

void TsDemux::nit(const uint8_t* p, size_t n) {
    if (n < 2) return;
    const size_t len = std::min(n - 2, (size_t)(p[0] & 15) << 8 | p[1]);
    for (size_t k = 2; k + 2 <= 2 + len;) {
        const size_t l = p[k + 1];
        if (k + 2 + l > 2 + len) break;
        if (p[k] == 0x40) network_ = text(p + k + 2, l);
        k += 2 + l;
    }
}

void TsDemux::choose() {
    int best = 0, bestV = -1;
    for (const auto& [id, s] : services_) {
        bool video = false, audio = false;
        for (const auto& st : s.streams) { video |= isVideo(st.codec); audio |= isAudio(st.codec); }
        const int v = id == wanted_ ? 100 : !s.pmt ? 0 : (s.scrambled ? 0 : 4) + (video ? 2 : 0) + (audio ? 1 : 0);
        // the one playing stays unless another is clearly better: tables come one after the other
        if (v > bestV || (v == bestV && id == cur_)) { best = id; bestV = v; }
    }
    int vp = -1, ap = -1, vc = None, ac = None;
    const auto s = services_.find(best);
    if (s != services_.end()) for (const auto& st : s->second.streams) {
        if (vp < 0 && isVideo(st.codec)) { vp = st.pid; vc = st.codec; }
        // the first sound that can be played, else the first one
        const bool can = st.codec == MpegAudio || st.codec == AacAdts || st.codec == AacLatm;
        const bool have = ac == MpegAudio || ac == AacAdts || ac == AacLatm;
        if (isAudio(st.codec) && (ap < 0 || (can && !have))) { ap = st.pid; ac = st.codec; }
    }
    if (best == cur_ && vp == vPid_ && ap == aPid_ && vc == vCodec_ && ac == aCodec_) return;
    cur_ = best; vPid_ = vp; aPid_ = ap; vCodec_ = vc; aCodec_ = ac;
    v_ = Asm(); a_ = Asm();
    lastT_ = -1;
    scrRun_ = 0;
    if (onService) onService();
}

// ---------------------------------------------------------------- PES

int64_t TsDemux::unwrap(int64_t t) {
    constexpr int64_t W = 1ll << 33;
    if (lastT_ < 0) lastT_ = t + W;  // never below 0
    int64_t d = (t - lastT_) & (W - 1);
    if (d >= W / 2) d -= W;
    return lastT_ = lastT_ + d;
}

void TsDemux::finish(Asm& a) {
    if (a.on && a.head.empty() && !a.pes.data.empty() && onPes) onPes(std::move(a.pes));
    a.on = false;
    a.pes = Pes();
}

void TsDemux::pes(Asm& a, int codec, bool video, const uint8_t* p, size_t n, bool start) {
    if (start) {
        finish(a);
        a.on = true;
        a.want = 0;
        a.head.clear();
        a.pes.codec = codec; a.pes.video = video;
        a.head.assign(p, p + n);
    } else {
        if (!a.on) return;
        if (!a.head.empty()) a.head.insert(a.head.end(), p, p + n);
        else a.pes.data.insert(a.pes.data.end(), p, p + n);
    }
    if (!a.head.empty()) {
        const auto& h = a.head;
        if (h.size() < 9 || h.size() < 9u + h[8]) return;
        if (h[0] || h[1] || h[2] != 1 || (h[6] & 0xc0) != 0x80) { a.on = false; return; }
        if (h[6] & 0x30) { scrambled_++; a.on = false; return; }
        auto stamp = [&](size_t i) { return (int64_t)(h[i] >> 1 & 7) << 30 | (int64_t)h[i + 1] << 22 | (int64_t)(h[i + 2] >> 1) << 15 | (int64_t)h[i + 3] << 7 | h[i + 4] >> 1; };
        if (h[7] & 0x80 && h[8] >= 5) {
            a.pes.pts = unwrap(stamp(9));
            a.pes.dts = (h[7] & 0x40) && h[8] >= 10 ? unwrap(stamp(14)) : a.pes.pts;
        }
        const size_t len = (size_t)h[4] << 8 | h[5], skip = 9u + h[8];
        a.want = len && len + 6 > skip ? len + 6 - skip : 0;
        a.pes.data.assign(h.begin() + (long)skip, h.end());
        a.head.clear();
    }
    if (a.want && a.pes.data.size() >= a.want) { a.pes.data.resize(a.want); finish(a); }
    else if (a.pes.data.size() > (8u << 20)) a.on = false;
}

// ---------------------------------------------------------------- text

static void utf8(std::string& o, uint32_t c) {
    if (c < 0x20 || (c >= 0x80 && c < 0xa0)) return;  // control codes: emphasis, new line
    if (c < 0x80) o += (char)c;
    else if (c < 0x800) { o += (char)(0xc0 | c >> 6); o += (char)(0x80 | (c & 63)); }
    else if (c < 0x10000) { o += (char)(0xe0 | c >> 12); o += (char)(0x80 | (c >> 6 & 63)); o += (char)(0x80 | (c & 63)); }
}

static bool validUtf8(const uint8_t* p, size_t n, bool* wide) {
    *wide = false;
    for (size_t i = 0; i < n;) {
        const int k = p[i] < 0x80 ? 0 : (p[i] & 0xe0) == 0xc0 ? 1 : (p[i] & 0xf0) == 0xe0 ? 2 : (p[i] & 0xf8) == 0xf0 ? 3 : -1;
        if (k < 0 || i + (size_t)k >= n + (k == 0)) return false;
        for (int j = 1; j <= k; j++) if ((p[i + (size_t)j] & 0xc0) != 0x80) return false;
        if (k) *wide = true;
        i += (size_t)k + 1;
    }
    return true;
}

std::string TsDemux::text(const uint8_t* p, size_t n) {
    std::string o;
    if (!n) return o;
    int set = 0;  // 0: ISO 6937, else ISO 8859-set
    if (p[0] < 0x20) {
        const int c = p[0];
        p++; n--;
        if (c == 0x15) { for (size_t i = 0; i < n; i++) if (p[i] >= 0x20) o += (char)p[i]; bool w; return validUtf8((const uint8_t*)o.data(), o.size(), &w) ? o : ""; }
        if (c == 0x11) { for (size_t i = 0; i + 1 < n; i += 2) { const uint32_t u = (uint32_t)p[i] << 8 | p[i + 1]; if (u < 0xd800 || u > 0xdfff) utf8(o, u); } return o; }
        if (c == 0x10) { if (n < 2) return o; set = p[1]; p += 2; n -= 2; }
        else if (c <= 0x0b) set = c + 4;
        else return o;  // Korean, Chinese and private codings
    } else {
        // what amateur encoders write without naming a character set is mostly UTF-8
        bool w;
        if (validUtf8(p, n, &w) && w) { for (size_t i = 0; i < n; i++) if (p[i] >= 0x20) o += (char)p[i]; return o; }
    }
    static const uint16_t upper6937[96] = {
        0xa0, 0xa1, 0xa2, 0xa3, 0x20ac, 0xa5, 0, 0xa7, 0xa4, 0x2018, 0x201c, 0xab, 0x2190, 0x2191, 0x2192, 0x2193,
        0xb0, 0xb1, 0xb2, 0xb3, 0xd7, 0xb5, 0xb6, 0xb7, 0xf7, 0x2019, 0x201d, 0xbb, 0xbc, 0xbd, 0xbe, 0xbf,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0x2015, 0xb9, 0xae, 0xa9, 0x2122, 0x266a, 0xac, 0xa6, 0, 0, 0, 0, 0x215b, 0x215c, 0x215d, 0x215e,
        0x2126, 0xc6, 0x110, 0xaa, 0x126, 0, 0x132, 0x13f, 0x141, 0xd8, 0x152, 0xba, 0xde, 0x166, 0x14a, 0x149,
        0x138, 0xe6, 0x111, 0xf0, 0x127, 0x131, 0x133, 0x140, 0x142, 0xf8, 0x153, 0xdf, 0xfe, 0x167, 0x14b, 0xad};
    // accent codes 0xc1..0xcf stand before their letter; Unicode puts the combining mark behind it
    static const uint16_t mark[16] = {0, 0x300, 0x301, 0x302, 0x303, 0x304, 0x306, 0x307, 0x308, 0, 0x30a, 0x327, 0, 0x30b, 0x328, 0x30c};
    // the common ones as one character
    static const struct { uint8_t a; char l; uint16_t c; } whole[] = {
        {1, 'a', 0xe0}, {1, 'e', 0xe8}, {1, 'i', 0xec}, {1, 'o', 0xf2}, {1, 'u', 0xf9}, {1, 'A', 0xc0}, {1, 'E', 0xc8},
        {2, 'a', 0xe1}, {2, 'e', 0xe9}, {2, 'i', 0xed}, {2, 'o', 0xf3}, {2, 'u', 0xfa}, {2, 'A', 0xc1}, {2, 'E', 0xc9}, {2, 'O', 0xd3},
        {3, 'a', 0xe2}, {3, 'e', 0xea}, {3, 'i', 0xee}, {3, 'o', 0xf4}, {3, 'u', 0xfb}, {4, 'n', 0xf1}, {4, 'a', 0xe3}, {4, 'o', 0xf5}, {4, 'N', 0xd1},
        {8, 'a', 0xe4}, {8, 'o', 0xf6}, {8, 'u', 0xfc}, {8, 'A', 0xc4}, {8, 'O', 0xd6}, {8, 'U', 0xdc}, {8, 'e', 0xeb}, {8, 'i', 0xef},
        {10, 'a', 0xe5}, {10, 'A', 0xc5}, {11, 'c', 0xe7}, {11, 'C', 0xc7}};
    for (size_t i = 0; i < n; i++) {
        const uint8_t c = p[i];
        if (c < 0xa0) { utf8(o, c); continue; }
        if (set == 0) {
            if (c >= 0xc1 && c <= 0xcf && i + 1 < n) {
                const char l = (char)p[++i];
                uint32_t u = 0;
                for (const auto& w : whole) if (w.a == (c & 15) && w.l == l) u = w.c;
                if (u) utf8(o, u); else { utf8(o, (uint8_t)l); if (mark[c & 15]) utf8(o, mark[c & 15]); }
            } else if (upper6937[c - 0xa0]) utf8(o, upper6937[c - 0xa0]);
        } else if (set == 5) utf8(o, c == 0xa0 ? 0xa0 : c == 0xad ? 0xad : c == 0xf0 ? 0x2116 : c == 0xfd ? 0xa7 : 0x400u + (c - 0xa0));
        else if (set == 7) utf8(o, c >= 0xb4 && c != 0xb7 && c != 0xbb && c != 0xbd ? 0x370u + (c - 0xa0) : c);
        else if (set == 6) { if (c >= 0xc1) utf8(o, 0x600u + (c - 0xa0)); }
        else if (set == 8) { if (c >= 0xe0 && c <= 0xfa) utf8(o, 0x5d0u + (c - 0xe0)); }
        else if (set == 11) utf8(o, 0xe00u + (c - 0xa0));
        else if (set == 9 && (c == 0xd0 || c == 0xdd || c == 0xde || c == 0xf0 || c == 0xfd || c == 0xfe))
            utf8(o, c == 0xd0 ? 0x11e : c == 0xdd ? 0x130 : c == 0xde ? 0x15e : c == 0xf0 ? 0x11f : c == 0xfd ? 0x131 : 0x15f);
        else if (set == 2 || set == 4 || set == 10 || set == 13 || set == 14) {
            static const uint16_t l2[96] = {
                0xa0, 0x104, 0x2d8, 0x141, 0xa4, 0x13d, 0x15a, 0xa7, 0xa8, 0x160, 0x15e, 0x164, 0x179, 0xad, 0x17d, 0x17b,
                0xb0, 0x105, 0x2db, 0x142, 0xb4, 0x13e, 0x15b, 0x2c7, 0xb8, 0x161, 0x15f, 0x165, 0x17a, 0x2dd, 0x17e, 0x17c,
                0x154, 0xc1, 0xc2, 0x102, 0xc4, 0x139, 0x106, 0xc7, 0x10c, 0xc9, 0x118, 0xcb, 0x11a, 0xcd, 0xce, 0x10e,
                0x110, 0x143, 0x147, 0xd3, 0xd4, 0x150, 0xd6, 0xd7, 0x158, 0x16e, 0xda, 0x170, 0xdc, 0xdd, 0x162, 0xdf,
                0x155, 0xe1, 0xe2, 0x103, 0xe4, 0x13a, 0x107, 0xe7, 0x10d, 0xe9, 0x119, 0xeb, 0x11b, 0xed, 0xee, 0x10f,
                0x111, 0x144, 0x148, 0xf3, 0xf4, 0x151, 0xf6, 0xf7, 0x159, 0x16f, 0xfa, 0x171, 0xfc, 0xfd, 0x163, 0x2d9};
            utf8(o, set == 2 ? l2[c - 0xa0] : c);
        } else utf8(o, set == 15 && c == 0xa4 ? 0x20ac : c);
    }
    return o;
}

// ---------------------------------------------------------------- picture size

namespace {
// bits of a NAL unit without its emulation prevention bytes
struct Nal {
    std::vector<uint8_t> b;
    size_t at = 0;
    Nal(const uint8_t* p, size_t n) {
        int z = 0;
        for (size_t i = 0; i < n && b.size() < 512; i++) {
            if (z >= 2 && p[i] == 3) { z = 0; continue; }
            b.push_back(p[i]);
            z = p[i] ? 0 : z + 1;
        }
    }
    unsigned u(int k) { unsigned v = 0; while (k--) { v = v << 1 | (at < b.size() * 8 ? b[at / 8] >> (7 - at % 8) & 1u : 0u); at++; } return v; }
    unsigned ue() { int z = 0; while (!u(1) && z < 31) { z++; if (at > b.size() * 8) return 0; } return (1u << z) - 1 + (z ? u(z) : 0); }
    int se() { const unsigned v = ue(); return v & 1 ? (int)((v + 1) / 2) : -(int)(v / 2); }
    bool over() const { return at > b.size() * 8; }
};

void aspect(Nal& r, TsDemux::Size* o) {
    static const uint8_t t[17][2] = {{1, 1}, {1, 1}, {12, 11}, {10, 11}, {16, 11}, {40, 33}, {24, 11}, {20, 11}, {32, 11}, {80, 33}, {18, 11}, {15, 11}, {64, 33}, {160, 99}, {4, 3}, {3, 2}, {2, 1}};
    if (!r.u(1)) return;
    const unsigned i = r.u(8);
    if (i == 255) { const int w = (int)r.u(16), h = (int)r.u(16); if (w && h && !r.over()) { o->parW = w; o->parH = h; } }
    else if (i < 17) { o->parW = t[i][0]; o->parH = t[i][1]; }
}

bool sps264(const uint8_t* p, size_t n, TsDemux::Size* o) {
    Nal r(p, n);
    const unsigned prof = r.u(8);
    r.u(16);
    r.ue();
    unsigned chroma = 1;
    if (prof == 100 || prof == 110 || prof == 122 || prof == 244 || prof == 44 || prof == 83 || prof == 86 || prof == 118 || prof == 128) {
        chroma = r.ue();
        if (chroma == 3) r.u(1);
        r.ue(); r.ue(); r.u(1);
        if (r.u(1)) for (int i = 0; i < (chroma == 3 ? 12 : 8); i++) if (r.u(1)) {
            int last = 8, next = 8;
            for (int j = 0; j < (i < 6 ? 16 : 64); j++) { if (next) next = (last + r.se() + 256) % 256; last = next ? next : last; }
        }
    }
    r.ue();
    const unsigned poc = r.ue();
    if (poc == 0) r.ue();
    else if (poc == 1) { r.u(1); r.se(); r.se(); const unsigned k = r.ue(); for (unsigned i = 0; i < k && i < 256; i++) r.se(); }
    r.ue(); r.u(1);
    const int w = (int)r.ue() + 1, h = (int)r.ue() + 1, frame = (int)r.u(1);
    if (!frame) r.u(1);
    r.u(1);
    int cl = 0, cr = 0, ct = 0, cb = 0;
    if (r.u(1)) { cl = (int)r.ue(); cr = (int)r.ue(); ct = (int)r.ue(); cb = (int)r.ue(); }
    const int sx = chroma == 1 || chroma == 2 ? 2 : 1, sy = (chroma == 1 ? 2 : 1) * (2 - frame);
    TsDemux::Size s;
    s.w = 16 * w - sx * (cl + cr);
    s.h = 16 * h * (2 - frame) - sy * (ct + cb);
    if (r.over() || s.w <= 0 || s.h <= 0 || s.w > 8192 || s.h > 8192) return false;
    if (r.u(1)) aspect(r, &s);
    *o = s;
    return true;
}

bool sps265(const uint8_t* p, size_t n, TsDemux::Size* o) {
    Nal r(p, n);
    r.u(4);
    const int sub = (int)r.u(3);
    r.u(1);
    r.u(8); r.u(32); r.u(32); r.u(16); r.u(8);  // general profile, tier and level: 96 bits
    bool pr[8] = {}, lv[8] = {};
    for (int i = 0; i < sub; i++) { pr[i] = r.u(1); lv[i] = r.u(1); }
    if (sub > 0) for (int i = sub; i < 8; i++) r.u(2);
    for (int i = 0; i < sub; i++) { if (pr[i]) { r.u(32); r.u(32); r.u(24); } if (lv[i]) r.u(8); }
    r.ue();
    const unsigned chroma = r.ue();
    if (chroma == 3) r.u(1);
    TsDemux::Size s;
    s.w = (int)r.ue(); s.h = (int)r.ue();
    if (r.u(1)) {
        const int sx = chroma == 1 || chroma == 2 ? 2 : 1, sy = chroma == 1 ? 2 : 1;
        const int a = (int)r.ue(), b = (int)r.ue(), c = (int)r.ue(), d = (int)r.ue();
        s.w -= sx * (a + b); s.h -= sy * (c + d);
    }
    if (r.over() || s.w <= 0 || s.h <= 0 || s.w > 8192 || s.h > 8192) return false;
    // up to the aspect ratio in the VUI: the short-term reference sets in between are what makes this
    // long; their layout is fixed enough to walk through
    r.ue(); r.ue();
    const unsigned poc = r.ue() + 4;
    const int all = (int)r.u(1);
    for (int i = all ? 0 : sub; i <= sub; i++) { r.ue(); r.ue(); r.ue(); }
    for (int i = 0; i < 6; i++) r.ue();
    if (r.u(1) && r.u(1)) {
        for (int size = 0; size < 4; size++) for (int m = 0; m < 6; m += size == 3 ? 3 : 1) {
            if (!r.u(1)) r.ue();
            else { const int k = std::min(64, 1 << (4 + (size << 1))); if (size > 1) r.se(); for (int i = 0; i < k; i++) r.se(); }
        }
    }
    r.u(2);
    if (r.u(1)) { r.u(8); r.ue(); r.ue(); r.u(1); }
    const unsigned sets = r.ue();
    std::vector<unsigned> num(sets < 65 ? sets : 0);
    for (unsigned i = 0; i < num.size(); i++) {
        if (i && r.u(1)) {  // predicted from the one before
            r.u(1); r.ue();
            unsigned k = 0;
            for (unsigned j = 0; j <= num[i - 1]; j++) { const bool used = r.u(1); bool delta = true; if (!used) delta = r.u(1); if (used || delta) k++; }
            num[i] = k;
        } else {
            const unsigned neg = r.ue(), pos = r.ue();
            if (neg > 16 || pos > 16) { *o = s; return true; }
            for (unsigned j = 0; j < neg + pos; j++) { r.ue(); r.u(1); }
            num[i] = neg + pos;
        }
    }
    if (r.u(1)) { const unsigned k = r.ue(); for (unsigned i = 0; i < k && i < 33; i++) { r.u((int)std::min(poc, 16u)); r.u(1); } }
    r.u(2);
    if (!r.over() && r.u(1)) aspect(r, &s);
    *o = s;
    return true;
}
}  // namespace

bool TsDemux::videoSize(int codec, const uint8_t* p, size_t n, Size* out) {
    for (size_t i = 0; i + 5 < n; i++) {
        if (p[i] || p[i + 1] || p[i + 2] != 1) continue;
        const int t = codec == H264 ? p[i + 3] & 31 : p[i + 3] >> 1 & 63;
        if (codec == H264 && t == 7) return sps264(p + i + 4, n - i - 4, out);
        if (codec == H265 && t == 33) return sps265(p + i + 5, n - i - 5, out);
        if (codec == H264 && (t == 1 || t == 5)) return false;  // the picture itself: nothing after it
        i += 2;
    }
    return false;
}
