// SPDX-License-Identifier: GPL-2.0-or-later
// USB (librtlsdr) and network (rtl_tcp) sample sources, see sdr_device.h.
#include "sdr_device.h"
#include "common.h"
#include "rtl-sdr.h"
#include <arpa/inet.h>
#include <cerrno>
#include <chrono>
#include <cstring>
#include <fcntl.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <unistd.h>

static int64_t monoMs() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

// ---------------------------------------------------------------- USB

UsbSdr::~UsbSdr() {
    rtlsdr_close(d_);  // libusb does not close a wrapped descriptor
    ::close(fd_);
    if (parkWrite_ >= 0) ::close(parkWrite_);
}

// The reader hangs inside librtlsdr and is left behind with this device, which is never destroyed.
// Its descriptor fd_ is a duplicate of Kotlin's USB connection and shares its open file: as long as
// fd_ names that file, usbfs keeps interface 0 claimed and the transfers pending, and a new
// connection to the same stick fails with BUSY until it is unplugged. So the number fd_ is kept
// (it can never be handed to a new connection), but the file behind it is swapped atomically for the
// read end of a pipe that nothing writes to. Once Kotlin closes its connection, the USB file goes
// with the last reference that a kernel call of the reader still holds: a poll() of libusb
// returns within a second (librtlsdr's timeout), a call blocked inside the kernel only when it
// returns, exactly as without the duplicate. Releasing the file releases the interface and kills
// the transfers. From then on the reader only meets the pipe: libusb waits for POLLOUT, which the
// read end of a pipe never reports, and with the write end kept open it never reports a hang-up
// either, so libusb sleeps instead of spinning on it; an ioctl (reap, cancel) fails with ENOTTY.
// The reader's libusb context is its own (one per device) and is never used again, so libusb's
// bookkeeping of the transfers it can no longer reap does not matter. Not tried on a device: a
// stick that hangs this way could not be reproduced.
void UsbSdr::abandon() {
    int p[2];
    if (pipe(p) != 0) {
        LOGE("abandon: no pipe (%d), the hung stick stays claimed until it is unplugged", errno);
        return;
    }
    fcntl(p[0], F_SETFD, FD_CLOEXEC);
    fcntl(p[1], F_SETFD, FD_CLOEXEC);
    if (dup2(p[0], fd_) != fd_) {
        LOGE("abandon: cannot park the USB descriptor (%d), the hung stick stays claimed until it is unplugged", errno);
        ::close(p[0]);
        ::close(p[1]);
        return;
    }
    fcntl(fd_, F_SETFD, FD_CLOEXEC);  // dup2() clears it
    ::close(p[0]);
    parkWrite_ = p[1];
}
int UsbSdr::tunerType() { return rtlsdr_get_tuner_type(d_); }

std::string UsbSdr::describe() {
    char manu[256] = {0}, prod[256] = {0}, serial[256] = {0};
    rtlsdr_get_usb_strings(d_, manu, prod, serial);
    return std::string(manu) + " " + prod;
}

std::vector<int> UsbSdr::gains() {
    std::vector<int> g;
    int n = rtlsdr_get_tuner_gains(d_, nullptr);
    if (n > 0) {
        g.resize(n);
        rtlsdr_get_tuner_gains(d_, g.data());
    }
    return g;
}

int UsbSdr::setGainMode(bool manual) { return rtlsdr_set_tuner_gain_mode(d_, manual ? 1 : 0); }
int UsbSdr::setGain(int tenthDb) { return rtlsdr_set_tuner_gain(d_, tenthDb); }
int UsbSdr::setAgc(bool on) { return rtlsdr_set_agc_mode(d_, on ? 1 : 0); }
// librtlsdr returns an error when the value does not change, so only real changes are sent
int UsbSdr::setPpm(int ppm) { return ppm == rtlsdr_get_freq_correction(d_) ? 0 : rtlsdr_set_freq_correction(d_, ppm); }
int UsbSdr::setBiasTee(bool on) { return rtlsdr_set_bias_tee(d_, on ? 1 : 0); }
int UsbSdr::setDirectSampling(int mode) { return rtlsdr_set_direct_sampling(d_, mode); }
int UsbSdr::setFrequency(uint64_t hz) { return hz > 0xffffffffULL ? -1 : rtlsdr_set_center_freq(d_, (uint32_t)hz); }
int UsbSdr::setSampleRate(uint32_t rate) { return rtlsdr_set_sample_rate(d_, rate); }
int UsbSdr::setTunerBandwidth(uint32_t hz) { return rtlsdr_set_tuner_bandwidth(d_, hz); }
int UsbSdr::resetBuffer() { return rtlsdr_reset_buffer(d_); }
int UsbSdr::readAsync(SampleCallback cb, void* ctx, uint32_t bufLen) { return rtlsdr_read_async(d_, cb, ctx, 16, bufLen); }
void UsbSdr::cancel() { rtlsdr_cancel_async(d_); }
void UsbSdr::markLost() { rtlsdr_mark_lost(d_); }

// ---------------------------------------------------------------- recording playback

FileSdr* FileSdr::open(const std::string& path, uint32_t rate, int64_t centerHz, int* err) {
    *err = -1;
    FILE* f = fopen(path.c_str(), "rb");
    if (!f || rate == 0) {
        if (f) fclose(f);
        LOGW("playback: cannot open %s", path.c_str());
        return nullptr;
    }
    fseek(f, 0, SEEK_END);
    uint64_t size = (uint64_t)ftello(f);
    fseek(f, 0, SEEK_SET);
    if (size < 65536) {
        fclose(f);
        *err = -2;
        return nullptr;
    }
    *err = 0;
    size_t slash = path.find_last_of('/');
    LOGI("playback: %s, %.1f MB, %u S/s, centre %lld Hz", path.c_str(), size / 1e6, rate, (long long)centerHz);
    return new FileSdr(f, size, rate, centerHz, slash == std::string::npos ? path : path.substr(slash + 1));
}

FileSdr::~FileSdr() { fclose(f_); }

// Reads one buffer per tick at the recording's own pace; starts over at the end of the file.
int FileSdr::readAsync(SampleCallback cb, void* ctx, uint32_t bufLen) {
    stop_.store(false);
    std::vector<uint8_t> buf(bufLen);
    using clock = std::chrono::steady_clock;
    const auto tick = std::chrono::nanoseconds((int64_t)(1e9 * bufLen / 2.0 / rate_));
    auto next = clock::now();
    while (!stop_.load()) {
        size_t got = 0;
        int empty = 0;  // reads in a row that gave nothing
        while (got < bufLen && !stop_.load()) {
            size_t n = fread(buf.data() + got, 1, bufLen - got, f_);
            if (n == 0) {  // end of file: loop (an odd file length must not swap I and Q)
                // a read error or a file that became empty (deleted, truncated) would loop here
                // forever: end the playback instead
                if (ferror(f_) || ++empty > 2) {
                    LOGW("playback: file unreadable or empty, stopped");
                    return -1;
                }
                fseek(f_, 0, SEEK_SET);
                pos_.store(0);
                if (got & 1) got--;
                continue;
            }
            empty = 0;
            got += n;
        }
        if (got < bufLen) break;  // stopped while reading
        pos_.store((uint64_t)ftello(f_));
        cb(buf.data(), bufLen, ctx);
        next += tick;
        std::this_thread::sleep_until(next);
        if (clock::now() - next > std::chrono::seconds(1)) next = clock::now();  // after a stall: no catch-up burst
    }
    return 0;
}

// ---------------------------------------------------------------- rtl_tcp

// Reads exactly n bytes (header); false on timeout, close or error.
static bool recvAll(int fd, uint8_t* p, size_t n) {
    while (n > 0) {
        ssize_t r = recv(fd, p, n, 0);
        if (r < 0 && errno == EINTR) continue;
        if (r <= 0) return false;
        p += r;
        n -= (size_t)r;
    }
    return true;
}

static void setTimeouts(int fd, int ms) {
    timeval tv{ms / 1000, (ms % 1000) * 1000};
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof tv);
}

// Non-blocking connect so an unreachable address gives up after timeoutMs instead of ~2 min.
static int connectWithTimeout(const addrinfo* ai, int timeoutMs) {
    int fd = socket(ai->ai_family, ai->ai_socktype | SOCK_CLOEXEC, ai->ai_protocol);
    if (fd < 0) return -1;
    int fl = fcntl(fd, F_GETFL, 0);
    fcntl(fd, F_SETFL, fl | O_NONBLOCK);
    int r = ::connect(fd, ai->ai_addr, ai->ai_addrlen);
    if (r < 0 && errno == EINPROGRESS) {
        pollfd p{fd, POLLOUT, 0};
        r = poll(&p, 1, timeoutMs);
        int soErr = 0;
        socklen_t len = sizeof soErr;
        if (r == 1 && getsockopt(fd, SOL_SOCKET, SO_ERROR, &soErr, &len) == 0 && soErr == 0) r = 0;
        else r = -1;
    }
    if (r < 0) {
        ::close(fd);
        return -1;
    }
    fcntl(fd, F_SETFL, fl);
    return fd;
}

TcpSdr* TcpSdr::connect(const std::string& host, int port, int timeoutMs, int* err) {
    *err = -1;
    addrinfo hints{};
    hints.ai_family = AF_UNSPEC;
    hints.ai_socktype = SOCK_STREAM;
    addrinfo* res = nullptr;
    std::string portStr = std::to_string(port);
    if (getaddrinfo(host.c_str(), portStr.c_str(), &hints, &res) != 0 || !res) {
        LOGW("rtl_tcp: cannot resolve the server name");  // no address in the log (privacy)
        return nullptr;
    }
    int fd = -1;
    for (addrinfo* ai = res; ai && fd < 0; ai = ai->ai_next) fd = connectWithTimeout(ai, timeoutMs);
    freeaddrinfo(res);
    if (fd < 0) {
        LOGW("rtl_tcp: no connection to the server");
        return nullptr;
    }
    int one = 1;
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);  // commands go out at once
    // a fixed receive buffer (~0.1-0.3 s of samples) keeps the delay after a retune short;
    // without it Android's autotuning lets several seconds pile up on a slow WLAN
    int rcv = 768 * 1024;
    setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &rcv, sizeof rcv);
    setTimeouts(fd, timeoutMs);

    // rtl_tcp serves one client at a time: a second one is accepted by the kernel but gets no
    // header until the first disconnects (-3), anything else is not rtl_tcp (-2)
    uint8_t hdr[12];
    errno = 0;
    bool got = recvAll(fd, hdr, sizeof hdr);
    if (!got || memcmp(hdr, "RTL0", 4) != 0) {
        bool timeout = !got && (errno == EAGAIN || errno == EWOULDBLOCK);
        LOGW("rtl_tcp: server %s", timeout ? "sent no header (busy?)" : "did not send the RTL0 header");
        ::close(fd);
        *err = timeout ? -3 : -2;
        return nullptr;
    }
    uint32_t tuner, gainCount;
    memcpy(&tuner, hdr + 4, 4);
    memcpy(&gainCount, hdr + 8, 4);
    // the reader wakes up every 500 ms to notice quit_; sending gives up after 1 s
    setTimeouts(fd, 500);
    timeval stv{1, 0};
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &stv, sizeof stv);
    *err = 0;
    LOGI("rtl_tcp: connected, tuner %u, %u gains", ntohl(tuner), ntohl(gainCount));
    return new TcpSdr(fd, (int)ntohl(tuner), host + ":" + portStr);
}

TcpSdr::TcpSdr(int fd, int tuner, std::string peer)
    : fd_(fd), tuner_(tuner), peer_(std::move(peer)) {
    reader_ = std::thread([this] { readerLoop(); });
}

TcpSdr::~TcpSdr() {
    cancel();
    quit_.store(true);
    shutdown(fd_, SHUT_RDWR);  // wakes the reader at once
    if (reader_.joinable()) reader_.join();
    ::close(fd_);
}

std::string TcpSdr::describe() { return "rtl_tcp " + peer_; }

// rtl_tcp only reports how many gain steps there are; the values are librtlsdr's tables.
std::vector<int> TcpSdr::gains() {
    switch (tuner_) {
        case 1: return {-10, 15, 40, 65, 90, 115, 140, 165, 190, 215, 240, 290, 340, 420};
        case 2: return {-99, -40, 71, 179, 192};
        case 3: return {-99, -73, -65, -63, -60, -58, -54, 58, 61, 63, 65, 67, 68, 70, 71, 179, 181, 182, 184, 186, 188, 191, 197};
        case 5:
        case 6:
            return {0, 9, 14, 27, 37, 77, 87, 125, 144, 157, 166, 197, 207, 229, 254, 280, 297, 328,
                    338, 364, 372, 386, 402, 421, 434, 439, 445, 480, 496};
        default: return {};
    }
}

int TcpSdr::setPpm(int ppm) {
    if (ppm == ppm_) return 0;
    ppm_ = ppm;
    return cmd(0x05, (uint32_t)ppm);
}

int TcpSdr::setSampleRate(uint32_t rate) {
    int r = cmd(0x02, rate);
    // what is still buffered on the way was sampled at the old rate
    discardUntilMs_.store(monoMs() + 200);
    return r;
}

// One 5-byte command; a failed send means the connection is gone.
int TcpSdr::cmd(uint8_t c, uint32_t param) {
    if (dead_.load()) return kNoDevice;
    uint8_t b[5];
    b[0] = c;
    uint32_t be = htonl(param);
    memcpy(b + 1, &be, 4);
    std::lock_guard<std::mutex> l(sendMtx_);
    ssize_t r = send(fd_, b, sizeof b, MSG_NOSIGNAL);
    if (r != (ssize_t)sizeof b) {
        LOGW("rtl_tcp: command 0x%02x not sent (%s)", c, strerror(errno));
        dead_.store(true);
        return kNoDevice;
    }
    return 0;
}

// Runs for the whole connection. Collects full buffers of bufLen_ bytes and hands them to the
// Engine while readAsync() is active, otherwise throws the samples away (I/Q pairs stay aligned).
void TcpSdr::readerLoop() {
    std::vector<uint8_t> acc;
    acc.reserve(1 << 20);
    std::vector<uint8_t> tmp(64 * 1024);
    int idleTimeouts = 0;
    while (!quit_.load()) {
        ssize_t n = recv(fd_, tmp.data(), tmp.size(), 0);
        if (n < 0 && (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK)) {
            // rtl_tcp streams without pause: 5 s of silence means the server or network is gone
            if (++idleTimeouts >= 10) {
                LOGW("rtl_tcp: no data for 5 s");
                break;
            }
            continue;
        }
        if (n <= 0) {
            if (!quit_.load()) LOGW("rtl_tcp: connection closed (%s)", n == 0 ? "by server" : strerror(errno));
            break;
        }
        idleTimeouts = 0;
        bytesIn_.fetch_add((uint64_t)n, std::memory_order_relaxed);
        std::lock_guard<std::mutex> l(cbMtx_);
        if (!active_ || monoMs() < discardUntilMs_.load()) {
            // drop everything but an odd last byte, so the next buffer still starts with I
            size_t total = acc.size() + (size_t)n;
            uint8_t last = tmp[n - 1];
            acc.clear();
            if (total & 1) acc.push_back(last);
            continue;
        }
        acc.insert(acc.end(), tmp.begin(), tmp.begin() + n);
        size_t off = 0;
        while (acc.size() - off >= bufLen_) {
            cb_(acc.data() + off, bufLen_, ctx_);
            off += bufLen_;
        }
        if (off) acc.erase(acc.begin(), acc.begin() + (ptrdiff_t)off);
    }
    dead_.store(true);
    std::lock_guard<std::mutex> l(cbMtx_);
    cbCv_.notify_all();
}

size_t TcpSdr::inFlightBytes() {
    int n = 0;
    if (ioctl(fd_, FIONREAD, &n) != 0 || n < 0) n = 0;
    return (size_t)n;
}

int TcpSdr::readAsync(SampleCallback cb, void* ctx, uint32_t bufLen) {
    std::unique_lock<std::mutex> l(cbMtx_);
    if (dead_.load()) return kNoDevice;
    cb_ = cb;
    ctx_ = ctx;
    bufLen_ = bufLen;
    active_ = true;
    cbCv_.wait(l, [this] { return !active_ || dead_.load(); });
    bool wasActive = active_;
    active_ = false;
    // ended by the connection, not by cancel()
    return (wasActive && dead_.load()) ? kNoDevice : 0;
}

// Returns once the reader is guaranteed not to call the callback any more (it runs under cbMtx_).
void TcpSdr::cancel() {
    std::lock_guard<std::mutex> l(cbMtx_);
    active_ = false;
    cbCv_.notify_all();
}
