// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// Complex FFT of a power of two, for the 1K to 32K symbols of DVB-T2. Real and imaginary parts in
// arrays of their own and no reordering step (Stockham, radix 4), so that the compiler can use its
// SIMD registers in every loop.
#include <cmath>
#include <vector>

namespace dvb::t2 {

class Fft {
public:
    explicit Fft(int n = 1024) { init(n); }
    void init(int n) {
        n_ = n;
        for (auto* v : {&ar_, &ai_, &br_, &bi_}) v->assign((size_t)n, 0.f);
        tw_.clear();
        for (int m = n; m >= 4; m /= 4) {
            const int q = m / 4;
            for (int k = 1; k <= 3; k++) for (int part = 0; part < 2; part++)
                for (int p = 0; p < q; p++) {
                    const double a = -2 * M_PI * k * p / m;
                    tw_.push_back((float)(part ? std::sin(a) : std::cos(a)));
                }
        }
    }
    int size() const { return n_; }
    // e^(-j 2 pi k n / N); the output is valid until the next call
    void run(const float* re, const float* im) {
        const float *xr = re, *xi = im;
        float *yr = ar_.data(), *yi = ai_.data();
        const float* t = tw_.data();
        int m = n_, s = 1;
        for (; m >= 4; m /= 4, s *= 4) {
            const int q = m / 4;
            if (s == 1) first(q, t, xr, xi, yr, yi); else stage(q, s, t, xr, xi, yr, yi);
            t += 6 * q;
            xr = yr; xi = yi;
            yr = yr == ar_.data() ? br_.data() : ar_.data();
            yi = yi == ai_.data() ? bi_.data() : ai_.data();
        }
        if (m == 2) {
            for (int i = 0; i < s; i++) {
                const float a = xr[i], b = xi[i], c = xr[i + s], d = xi[i + s];
                yr[i] = a + c; yi[i] = b + d;
                yr[i + s] = a - c; yi[i + s] = b - d;
            }
            xr = yr; xi = yi;
        }
        re_ = xr; im_ = xi;
    }
    const float* re() const { return re_; }
    const float* im() const { return im_; }

private:
    static void first(int q, const float* t, const float* __restrict xr, const float* __restrict xi,
                      float* __restrict yr, float* __restrict yi) {
        const float *c1 = t, *s1 = t + q, *c2 = t + 2 * q, *s2 = t + 3 * q, *c3 = t + 4 * q, *s3 = t + 5 * q;
        constexpr int B = 16;
        for (int p0 = 0; p0 < q; p0 += B) {
            float r[4][B], i[4][B];
            for (int k = 0; k < B; k++) {
                const int p = p0 + k;
                const float ar = xr[p] + xr[p + 2 * q], ai = xi[p] + xi[p + 2 * q];
                const float br = xr[p] - xr[p + 2 * q], bi = xi[p] - xi[p + 2 * q];
                const float cr = xr[p + q] + xr[p + 3 * q], ci = xi[p + q] + xi[p + 3 * q];
                const float dr = xi[p + 3 * q] - xi[p + q], di = xr[p + q] - xr[p + 3 * q];  // j (b - d)
                r[0][k] = ar + cr; i[0][k] = ai + ci;
                float u = br - dr, v = bi - di;
                r[1][k] = u * c1[p] - v * s1[p]; i[1][k] = u * s1[p] + v * c1[p];
                u = ar - cr; v = ai - ci;
                r[2][k] = u * c2[p] - v * s2[p]; i[2][k] = u * s2[p] + v * c2[p];
                u = br + dr; v = bi + di;
                r[3][k] = u * c3[p] - v * s3[p]; i[3][k] = u * s3[p] + v * c3[p];
            }
            for (int k = 0; k < B; k++) {
                float* o = yr + 4 * (p0 + k);
                float* e = yi + 4 * (p0 + k);
                o[0] = r[0][k]; o[1] = r[1][k]; o[2] = r[2][k]; o[3] = r[3][k];
                e[0] = i[0][k]; e[1] = i[1][k]; e[2] = i[2][k]; e[3] = i[3][k];
            }
        }
    }
    static void stage(int q, int s, const float* t, const float* xr, const float* xi, float* yr, float* yi) {
        for (int p = 0; p < q; p++) {
            const float c1 = t[p], s1 = t[p + q], c2 = t[p + 2 * q], s2 = t[p + 3 * q], c3 = t[p + 4 * q], s3 = t[p + 5 * q];
            const float *__restrict r0 = xr + s * p, *__restrict r1 = r0 + s * q, *__restrict r2 = r1 + s * q, *__restrict r3 = r2 + s * q;
            const float *__restrict i0 = xi + s * p, *__restrict i1 = i0 + s * q, *__restrict i2 = i1 + s * q, *__restrict i3 = i2 + s * q;
            float *__restrict o0 = yr + 4 * s * p, *__restrict o1 = o0 + s, *__restrict o2 = o1 + s, *__restrict o3 = o2 + s;
            float *__restrict e0 = yi + 4 * s * p, *__restrict e1 = e0 + s, *__restrict e2 = e1 + s, *__restrict e3 = e2 + s;
            for (int k = 0; k < s; k++) {
                const float ar = r0[k] + r2[k], ai = i0[k] + i2[k], br = r0[k] - r2[k], bi = i0[k] - i2[k];
                const float cr = r1[k] + r3[k], ci = i1[k] + i3[k], dr = i3[k] - i1[k], di = r1[k] - r3[k];
                o0[k] = ar + cr; e0[k] = ai + ci;
                const float u1 = br - dr, v1 = bi - di, u2 = ar - cr, v2 = ai - ci, u3 = br + dr, v3 = bi + di;
                o1[k] = u1 * c1 - v1 * s1; e1[k] = u1 * s1 + v1 * c1;
                o2[k] = u2 * c2 - v2 * s2; e2[k] = u2 * s2 + v2 * c2;
                o3[k] = u3 * c3 - v3 * s3; e3[k] = u3 * s3 + v3 * c3;
            }
        }
    }
    int n_ = 0;
    std::vector<float> ar_, ai_, br_, bi_, tw_;
    const float *re_ = nullptr, *im_ = nullptr;
};

}  // namespace dvb::t2
