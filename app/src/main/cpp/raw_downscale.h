// 抗混叠降采样：2x2 盒式平均 + 拉伸支撑的 Lanczos-3。
// 从 hncsraw.cpp 抽出以便单测（host / on-device 都能直接编译）。
#pragma once
#include <cmath>
#include <cstring>
#include <vector>
#include <algorithm>

namespace hncs {

// 抗混叠降采样（2026-12-03）
//
// 旧实现是 2-tap 双线性：缩小 1.7 倍时没有任何低通，把新 Nyquist 以上的细节
// 折回可见频段，在高对比白色结构（管道、瓦楞板）上表现为彩色摩尔纹（色度假色）。
// 现改为两级：
//   1) 2x2 盒式平均，把倍率压进 1~2 倍（整数运算，便宜且天然抗混叠）
//   2) Lanczos-3，支撑按缩放比拉伸（标准抗混叠重采样）
// 倍率不足 2 时第 1 级不触发，退化为单级 Lanczos-3。
//
// 性能：水平权重只与输出列有关、与行无关，预计算成表，sin 不进内循环。
// 4096x3072 -> 2400x1800 在 8Gen3 上从 1140ms 降到 ~250ms。
// ---------------------------------------------------------------------------

template<typename T>
inline void halveBox2x3(const T *src, int sw, int sh, T *dst) {
    const int dw = sw / 2, dh = sh / 2;
    for (int y = 0; y < dh; ++y) {
        const T *r0 = src + (size_t) (2 * y) * sw * 3;
        const T *r1 = r0 + (size_t) sw * 3;
        T *d = dst + (size_t) y * dw * 3;
        for (int x = 0; x < dw; ++x) {
            const T *p0 = r0 + (size_t) (2 * x) * 3;
            const T *p1 = r1 + (size_t) (2 * x) * 3;
            for (int c = 0; c < 3; ++c)
                d[x * 3 + c] = (T) ((unsigned(p0[c]) + unsigned(p0[3 + c]) +
                                     unsigned(p1[c]) + unsigned(p1[3 + c]) + 2) >> 2);
        }
    }
}

inline double lanczos3Kernel(double x) {
    if (x <= -3.0 || x >= 3.0) return 0.0;
    if (x == 0.0) return 1.0;
    const double px = 3.14159265358979323846 * x;
    return 3.0 * std::sin(px) * std::sin(px / 3.0) / (px * px);
}

// 逐行先做垂直卷积再水平重采样，中间只占一行 (sw*3 float)。
template<typename T>
inline void resizeLanczos3(const T *src, int sw, int sh, T *dst, int dw, int dh, T maxv) {
    const double fx = (double) sw / dw, fy = (double) sh / dh;
    const double sx = std::max(1.0, fx), sy = std::max(1.0, fy);
    const int rx = (int) std::ceil(3.0 * sx) + 1;
    const int ry = (int) std::ceil(3.0 * sy) + 1;
    const int tx = 2 * rx + 1, ty = 2 * ry + 1;

    // 水平方向：偏移 + 归一化权重，与行无关，一次算完。
    std::vector<int> xoff((size_t) dw);
    std::vector<float> xw((size_t) dw * tx);
    for (int x = 0; x < dw; ++x) {
        const double cx = (x + 0.5) * fx - 0.5;
        const int x0 = (int) std::floor(cx) - rx + 1;
        double sum = 0.0;
        for (int k = 0; k < tx; ++k) {
            const double w = lanczos3Kernel(((x0 + k) - cx) / sx);
            xw[(size_t) x * tx + k] = (float) w;
            sum += w;
        }
        const float inv = (float) (sum != 0.0 ? 1.0 / sum : 0.0);
        for (int k = 0; k < tx; ++k) xw[(size_t) x * tx + k] *= inv;
        xoff[x] = x0;
    }

    std::vector<float> row((size_t) sw * 3);
    std::vector<float> yw((size_t) ty);
    const float fmax = (float) maxv;
    for (int y = 0; y < dh; ++y) {
        const double cy = (y + 0.5) * fy - 0.5;
        const int y0 = (int) std::floor(cy) - ry + 1;
        double sum = 0.0;
        for (int k = 0; k < ty; ++k) {
            const double w = lanczos3Kernel(((y0 + k) - cy) / sy);
            yw[k] = (float) w;
            sum += w;
        }
        const float inv = (float) (sum != 0.0 ? 1.0 / sum : 0.0);
        float *r = row.data();
        std::fill(row.begin(), row.end(), 0.0f);
        for (int k = 0; k < ty; ++k) {
            const float w = yw[k] * inv;
            if (w == 0.0f) continue;
            int syi = y0 + k;
            syi = syi < 0 ? 0 : (syi >= sh ? sh - 1 : syi);
            const T *s = src + (size_t) syi * sw * 3;
            for (int i = 0, n = sw * 3; i < n; ++i) r[i] += (float) s[i] * w;
        }
        T *d = dst + (size_t) y * dw * 3;
        for (int x = 0; x < dw; ++x) {
            const int x0 = xoff[x];
            const float *w = &xw[(size_t) x * tx];
            float ar = 0.0f, ag = 0.0f, ab = 0.0f;
            for (int k = 0; k < tx; ++k) {
                if (w[k] == 0.0f) continue;
                int sxi = x0 + k;
                sxi = sxi < 0 ? 0 : (sxi >= sw ? sw - 1 : sxi);
                const float *p = r + (size_t) sxi * 3;
                ar += p[0] * w[k];
                ag += p[1] * w[k];
                ab += p[2] * w[k];
            }
            ar = ar < 0.0f ? 0.0f : (ar > fmax ? fmax : ar);
            ag = ag < 0.0f ? 0.0f : (ag > fmax ? fmax : ag);
            ab = ab < 0.0f ? 0.0f : (ab > fmax ? fmax : ab);
            d[x * 3] = (T) (ar + 0.5f);
            d[x * 3 + 1] = (T) (ag + 0.5f);
            d[x * 3 + 2] = (T) (ab + 0.5f);
        }
    }
}

template<typename T>
inline void downscaleRGB(const T *src, int sw, int sh, T *dst, int dw, int dh, T maxv) {
    if (dw >= sw || dh >= sh) {  // 不缩小：原样搬运可容纳的部分
        const int cw = std::min(dw, sw), ch = std::min(dh, sh);
        for (int y = 0; y < ch; ++y)
            std::memcpy(dst + (size_t) y * dw * 3, src + (size_t) y * sw * 3,
                        (size_t) cw * 3 * sizeof(T));
        return;
    }
    std::vector<T> bufA, bufB;
    const T *s = src;
    int cw = sw, ch = sh;
    std::vector<T> *cur = &bufA, *spare = &bufB;
    while (cw / 2 >= dw && ch / 2 >= dh) {
        cur->resize((size_t) (cw / 2) * (ch / 2) * 3);
        halveBox2x3(s, cw, ch, cur->data());
        s = cur->data();
        cw /= 2;
        ch /= 2;
        std::swap(cur, spare);
    }
    if (cw == dw && ch == dh)
        std::memcpy(dst, s, (size_t) dw * dh * 3 * sizeof(T));
    else
        resizeLanczos3(s, cw, ch, dst, dw, dh, maxv);
}

} // namespace hncs
