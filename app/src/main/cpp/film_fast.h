#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <mutex>
#include <vector>

namespace filmfast {

constexpr float NORMAL_TOP = 2.88f;
constexpr float AXIS_NORMAL = 0.8f;
constexpr float HEADROOM_STOPS = 7.0f;
constexpr float INV_LN2 = 1.4426950408889634f;
constexpr float INV_PP_GAMMA = 1.0f / 1.8f;

struct FastTables {
    static constexpr int N18 = 4096;
    static constexpr int NSRGB = 8192;
    static constexpr int NEOTF = 4096;
    float pow18[N18 + 2]{};
    float srgbEnc[NSRGB + 2]{};
    float srgbOetfHdrt[NSRGB + 2]{};
    float srgbEotfHdrt[NEOTF + 2]{};

    FastTables() {
        for (int i = 0; i <= N18 + 1; ++i) {
            const double x = std::min(1.0, static_cast<double>(i) / N18);
            pow18[i] = static_cast<float>(std::pow(x, 1.8));
        }
        for (int i = 0; i <= NSRGB + 1; ++i) {
            const double x = std::min(1.0, static_cast<double>(i) / NSRGB);
            srgbEnc[i] = (x <= 0.0031308)
                ? static_cast<float>(x * 12.92)
                : static_cast<float>(1.055 * std::pow(x, 1.0 / 2.4) - 0.055);
            srgbOetfHdrt[i] = (x < 0.0030412825601275209)
                ? static_cast<float>(x * 12.92)
                : static_cast<float>(1.0550107189475866 * std::pow(x, 1.0 / 2.4) - 0.0550107189475866);
        }
        for (int i = 0; i <= NEOTF + 1; ++i) {
            const double x = std::min(1.0, static_cast<double>(i) / NEOTF);
            srgbEotfHdrt[i] = (x <= 0.04045)
                ? static_cast<float>(x / 12.92)
                : static_cast<float>(std::pow((x + 0.0550107189475866) / 1.0550107189475866, 2.4));
        }
    }
};

inline const FastTables &tables() {
    static FastTables inst;
    return inst;
}

inline float interpTable(const float *tab, int n, float x) {
    if (x <= 0.0f) return tab[0];
    if (x >= 1.0f) return tab[n];
    const float f = x * n;
    const int idx = static_cast<int>(f);
    const float frac = f - idx;
    const float v0 = tab[idx];
    return v0 + (tab[idx + 1] - v0) * frac;
}

inline float srgbEncode(float x) {
    if (x <= 0.0031308f) return x > 0.0f ? x * 12.92f : 0.0f;
    if (x >= 1.0f) return 1.0f;
    return interpTable(tables().srgbEnc, FastTables::NSRGB, x);
}

inline float srgbOetfHdrt(float x) {
    if (x < 0.0030412825601275209f) return x > 0.0f ? x * 12.92f : 0.0f;
    if (x >= 1.0f) return 1.0f;
    return interpTable(tables().srgbOetfHdrt, FastTables::NSRGB, x);
}

inline float srgbEotfHdrt(float x) {
    if (x <= 0.04045f) return x > 0.0f ? x / 12.92f : 0.0f;
    if (x >= 1.0f) return 1.0f;
    return interpTable(tables().srgbEotfHdrt, FastTables::NEOTF, x);
}

inline float rem6(float x) {
    float v = std::fmod(x, 6.0f);
    if (v < 0.0f) v += 6.0f;
    return v;
}

inline void rgbToHsv(float r, float g, float b, float &h, float &s, float &v) {
    float mx = r;
    if (g > mx) mx = g;
    if (b > mx) mx = b;
    float mn = r;
    if (g < mn) mn = g;
    if (b < mn) mn = b;
    const float d = mx - mn;
    const float ds = (d > 1e-12f) ? d : 1.0f;

    if (d <= 1e-12f) {
        h = 0.0f;
    } else if (mx == r) {
        h = rem6((g - b) / ds);
    } else if (mx == g) {
        h = rem6((b - r) / ds + 2.0f);
    } else {
        h = rem6((r - g) / ds + 4.0f);
    }
    s = (mx > 1e-12f) ? (d / mx) : 0.0f;
    v = mx;
}

inline void hsvToRgb(float h, float s, float v, float &r, float &g, float &b) {
    const float hh = rem6(h);
    const int i = static_cast<int>(std::floor(hh));
    const float f = hh - static_cast<float>(i);
    const float p = v * (1.0f - s);
    const float q = v * (1.0f - s * f);
    const float t = v * (1.0f - s * (1.0f - f));
    switch (i) {
        case 0: r = v; g = t; b = p; break;
        case 1: r = q; g = v; b = p; break;
        case 2: r = p; g = v; b = t; break;
        case 3: r = p; g = q; b = v; break;
        case 4: r = t; g = p; b = v; break;
        default: r = v; g = p; b = q; break;
    }
}

inline void applyHsmInPlace(
    float &r, float &g, float &b,
    const float *table, int hd, int sd, int vd, bool srgbEncoded
) {
    if (!table || hd <= 0 || sd <= 0 || vd <= 0) return;
    if (srgbEncoded) {
        r = srgbEncode(r);
        g = srgbEncode(g);
        b = srgbEncode(b);
    }
    if (r < 0.0f) r = 0.0f;
    if (g < 0.0f) g = 0.0f;
    if (b < 0.0f) b = 0.0f;

    float hue, sat, value;
    rgbToHsv(r, g, b, hue, sat, value);

    const float hs = hue * (hd / 6.0f);
    const float ss = sat * (sd - 1);
    const float hf0 = std::floor(hs);
    const int h0 = (static_cast<int>(hf0) % hd + hd) % hd;
    const float hf = hs - hf0;
    const int h1 = (h0 + 1) % hd;
    int s0 = static_cast<int>(std::floor(ss));
    if (s0 < 0) s0 = 0;
    if (s0 > sd - 2) s0 = sd - 2;
    if (s0 < 0) s0 = 0;
    const float sf = ss - s0;
    const int s1 = (s0 + 1 > sd - 1) ? (sd - 1) : (s0 + 1);

    float mh, ms, mv;
    if (vd > 1) {
        const float vc = std::clamp(value, 0.0f, 1.0f);
        const float vs = vc * (vd - 1);
        int v0 = static_cast<int>(std::floor(vs));
        if (v0 < 0) v0 = 0;
        if (v0 > vd - 2) v0 = vd - 2;
        const float vf = vs - v0;
        const int v1 = (v0 + 1 > vd - 1) ? (vd - 1) : (v0 + 1);
        const float w00 = (1.0f - vf) * (1.0f - hf) * (1.0f - sf);
        const float w01 = (1.0f - vf) * (1.0f - hf) * sf;
        const float w10 = (1.0f - vf) * hf * (1.0f - sf);
        const float w11 = (1.0f - vf) * hf * sf;
        const float u00 = vf * (1.0f - hf) * (1.0f - sf);
        const float u01 = vf * (1.0f - hf) * sf;
        const float u10 = vf * hf * (1.0f - sf);
        const float u11 = vf * hf * sf;
        const int i00 = ((v0 * hd + h0) * sd + s0) * 3;
        const int i01 = ((v0 * hd + h0) * sd + s1) * 3;
        const int i10 = ((v0 * hd + h1) * sd + s0) * 3;
        const int i11 = ((v0 * hd + h1) * sd + s1) * 3;
        const int j00 = ((v1 * hd + h0) * sd + s0) * 3;
        const int j01 = ((v1 * hd + h0) * sd + s1) * 3;
        const int j10 = ((v1 * hd + h1) * sd + s0) * 3;
        const int j11 = ((v1 * hd + h1) * sd + s1) * 3;
        mh = w00 * table[i00] + w01 * table[i01] + w10 * table[i10] + w11 * table[i11] +
             u00 * table[j00] + u01 * table[j01] + u10 * table[j10] + u11 * table[j11];
        ms = w00 * table[i00 + 1] + w01 * table[i01 + 1] + w10 * table[i10 + 1] + w11 * table[i11 + 1] +
             u00 * table[j00 + 1] + u01 * table[j01 + 1] + u10 * table[j10 + 1] + u11 * table[j11 + 1];
        mv = w00 * table[i00 + 2] + w01 * table[i01 + 2] + w10 * table[i10 + 2] + w11 * table[i11 + 2] +
             u00 * table[j00 + 2] + u01 * table[j01 + 2] + u10 * table[j10 + 2] + u11 * table[j11 + 2];
    } else {
        const float w00 = (1.0f - hf) * (1.0f - sf);
        const float w01 = (1.0f - hf) * sf;
        const float w10 = hf * (1.0f - sf);
        const float w11 = hf * sf;
        const int i00 = (h0 * sd + s0) * 3;
        const int i01 = (h0 * sd + s1) * 3;
        const int i10 = (h1 * sd + s0) * 3;
        const int i11 = (h1 * sd + s1) * 3;
        mh = w00 * table[i00] + w01 * table[i01] + w10 * table[i10] + w11 * table[i11];
        ms = w00 * table[i00 + 1] + w01 * table[i01 + 1] + w10 * table[i10 + 1] + w11 * table[i11 + 1];
        mv = w00 * table[i00 + 2] + w01 * table[i01 + 2] + w10 * table[i10 + 2] + w11 * table[i11 + 2];
    }

    const float h2 = rem6(hue + mh / 60.0f);
    const float s2 = std::clamp(sat * ms, 0.0f, 1.0f);
    const float v2 = std::max(value * mv, 0.0f);

    float or_, og_, ob_;
    hsvToRgb(h2, s2, v2, or_, og_, ob_);
    if (srgbEncoded) {
        auto srgbDec = [](float x) -> float {
            if (x <= 0.04045f) return x / 12.92f;
            return std::pow(std::max((x + 0.055f) / 1.055f, 0.0f), 2.4f);
        };
        or_ = srgbDec(or_);
        og_ = srgbDec(og_);
        ob_ = srgbDec(ob_);
    }
    r = or_;
    g = og_;
    b = ob_;
}

inline float sceneToAxis(float x) {
    if (x <= 0.0f) return 0.0f;
    if (x <= NORMAL_TOP) {
        const float t = std::min(x / NORMAL_TOP, 1.0f);
        return AXIS_NORMAL * std::pow(t, INV_PP_GAMMA);
    }
    const float log2v = std::log(std::max(x / NORMAL_TOP, 1.0f)) * INV_LN2;
    return std::min(AXIS_NORMAL + (1.0f - AXIS_NORMAL) * log2v / HEADROOM_STOPS, 1.0f);
}

inline int32_t evalLatticePixel(
    float c0, float c1, float c2,
    const float *lattice, int latticeN,
    const float *ppToSrgb,
    const FastTables &tab
) {
    const int m = latticeN - 1;
    const float pr = std::clamp(c0, 0.0f, 1.0f) * m;
    const float pg = std::clamp(c1, 0.0f, 1.0f) * m;
    const float pb = std::clamp(c2, 0.0f, 1.0f) * m;
    const int maxIdx = latticeN - 2;
    const int r0 = std::clamp(static_cast<int>(pr), 0, maxIdx);
    const int g0 = std::clamp(static_cast<int>(pg), 0, maxIdx);
    const int b0 = std::clamp(static_cast<int>(pb), 0, maxIdx);
    const float fr = pr - r0;
    const float fg = pg - g0;
    const float fb = pb - b0;
    const int s0 = latticeN * 3;
    const int s1 = latticeN * s0;
    const int base = b0 * s1 + g0 * s0 + r0 * 3;

    float ep[3];
    for (int c = 0; c < 3; ++c) {
        const float c000 = lattice[base + c];
        const float c100 = lattice[base + 3 + c];
        const float c010 = lattice[base + s0 + c];
        const float c110 = lattice[base + s0 + 3 + c];
        const float c001 = lattice[base + s1 + c];
        const float c101 = lattice[base + s1 + 3 + c];
        const float c011 = lattice[base + s1 + s0 + c];
        const float c111 = lattice[base + s1 + s0 + 3 + c];
        const float y0 = (c000 + fr * (c100 - c000)) + fg * ((c010 + fr * (c110 - c010)) - (c000 + fr * (c100 - c000)));
        const float y1 = (c001 + fr * (c101 - c001)) + fg * ((c011 + fr * (c111 - c011)) - (c001 + fr * (c101 - c001)));
        const float u = std::clamp(y0 + fb * (y1 - y0), 0.0f, 1.0f);
        ep[c] = interpTable(tab.pow18, FastTables::N18, u);
    }

    const float sr = ppToSrgb[0] * ep[0] + ppToSrgb[1] * ep[1] + ppToSrgb[2] * ep[2];
    const float sg = ppToSrgb[3] * ep[0] + ppToSrgb[4] * ep[1] + ppToSrgb[5] * ep[2];
    const float sb = ppToSrgb[6] * ep[0] + ppToSrgb[7] * ep[1] + ppToSrgb[8] * ep[2];

    const float er = srgbEncode(sr);
    const float eg = srgbEncode(sg);
    const float eb = srgbEncode(sb);

    const int r8 = std::clamp(static_cast<int>(er * 255.0f + 0.5f), 0, 255);
    const int g8 = std::clamp(static_cast<int>(eg * 255.0f + 0.5f), 0, 255);
    const int b8 = std::clamp(static_cast<int>(eb * 255.0f + 0.5f), 0, 255);
    return static_cast<int32_t>(0xFF000000u | (static_cast<uint32_t>(r8) << 16) | (static_cast<uint32_t>(g8) << 8) | static_cast<uint32_t>(b8));
}

} // namespace filmfast
