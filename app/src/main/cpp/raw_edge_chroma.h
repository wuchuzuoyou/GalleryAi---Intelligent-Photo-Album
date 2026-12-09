#pragma once

#include <algorithm>
#include <cmath>
#include <vector>

namespace dng {

// Edge-gated luma-guided chroma filter in white-balanced linear space.
// Runs right after demosaic + median_filter using O(W) rolling buffers so
// 50MP frames never incur full-frame float allocations.
//
// Why this eliminates residual wire/branch color fringes without losing colour:
// - Across a genuine colour boundary, (R-G) and (B-G) step monotonically with Y,
//   so the local affine fit a*Y + b preserves sharp object colours.
// - Demosaic zipper, sub-pixel Bayer aliasing, and minor channel misalignment
//   oscillate or overshoot orthogonally to Y and are rejected by a*Y + b.
// - Gating by local relative luminance std-dev keeps flat areas (and isoluminant
//   fine coloured details) completely untouched.
inline void suppressEdgeChromaFringe(unsigned short (*pixels)[4], int width, int height,
                                     float white) {
    constexpr int radius = 3;
    constexpr int k = 2 * radius + 1;
    if (!pixels || width < k + 1 || height < k + 1 || white <= 0.0f) return;

    const float invWhite = 1.0f / white;
    const float invK = 1.0f / float(k);

    struct Stage1 {
        float mi, mYY, mpRg, mYrg, mpBg, mYbg;
    };
    struct Stage2 {
        float aRg, bRg, aBg, bBg, edgeW;
    };

    std::vector<Stage1> inRow(width);
    std::vector<Stage1> buf1(size_t(k) * width);
    std::vector<Stage2> midRow(width);
    std::vector<Stage2> buf2(size_t(k) * width);

    auto row1 = [&](int y) { return buf1.data() + size_t(std::clamp(y, 0, height - 1) % k) * width; };
    auto row2 = [&](int y) { return buf2.data() + size_t(std::clamp(y, 0, height - 1) % k) * width; };

    for (int yIn = 0; yIn < height + 2 * radius; ++yIn) {
        if (yIn < height) {
            const auto *src = pixels + size_t(yIn) * width;
            for (int x = 0; x < width; ++x) {
                const float r = src[x][0] * invWhite;
                const float g = src[x][1] * invWhite;
                const float b = src[x][2] * invWhite;
                const float y = 0.25f * r + 0.5f * g + 0.25f * b;
                const float rg = r - g;
                const float bg = b - g;
                inRow[x] = {y, y * y, rg, y * rg, bg, y * bg};
            }
            Stage1 *dst1 = buf1.data() + size_t(yIn % k) * width;
            double s0 = 0, s1 = 0, s2 = 0, s3 = 0, s4 = 0, s5 = 0;
            for (int dx = -radius; dx <= radius; ++dx) {
                const auto &v = inRow[std::clamp(dx, 0, width - 1)];
                s0 += v.mi; s1 += v.mYY; s2 += v.mpRg; s3 += v.mYrg; s4 += v.mpBg; s5 += v.mYbg;
            }
            for (int x = 0; x < width; ++x) {
                dst1[x] = {
                    float(s0) * invK, float(s1) * invK,
                    float(s2) * invK, float(s3) * invK,
                    float(s4) * invK, float(s5) * invK,
                };
                if (x + 1 < width) {
                    const auto &addV = inRow[std::min(width - 1, x + radius + 1)];
                    const auto &subV = inRow[std::max(0, x - radius)];
                    s0 += addV.mi - subV.mi;
                    s1 += addV.mYY - subV.mYY;
                    s2 += addV.mpRg - subV.mpRg;
                    s3 += addV.mYrg - subV.mYrg;
                    s4 += addV.mpBg - subV.mpBg;
                    s5 += addV.mYbg - subV.mYbg;
                }
            }
        }

        const int yMid = yIn - radius;
        if (yMid >= 0 && yMid < height) {
            for (int x = 0; x < width; ++x) {
                float s0 = 0, s1 = 0, s2 = 0, s3 = 0, s4 = 0, s5 = 0;
                for (int dy = -radius; dy <= radius; ++dy) {
                    const auto &v = row1(yMid + dy)[x];
                    s0 += v.mi; s1 += v.mYY; s2 += v.mpRg; s3 += v.mYrg; s4 += v.mpBg; s5 += v.mYbg;
                }
                const float mi = s0 * invK;
                const float var = std::max(0.0f, s1 * invK - mi * mi);
                const float miFloor = std::max(mi, 0.02f);
                const float eps = 5e-4f * miFloor * miFloor + 1e-6f;
                const float invDen = 1.0f / (var + eps);
                const float mpRg = s2 * invK;
                const float mpBg = s4 * invK;
                const float aRg = (s3 * invK - mi * mpRg) * invDen;
                const float aBg = (s5 * invK - mi * mpBg) * invDen;
                const float relStd = std::sqrt(var) / std::max(mi, 0.03f);
                const float w = std::clamp((relStd - 0.04f) / 0.08f, 0.0f, 1.0f);
                midRow[x] = {aRg, mpRg - aRg * mi, aBg, mpBg - aBg * mi, w};
            }
            Stage2 *dst2 = buf2.data() + size_t(yMid % k) * width;
            double s0 = 0, s1 = 0, s2 = 0, s3 = 0;
            for (int dx = -radius; dx <= radius; ++dx) {
                const auto &v = midRow[std::clamp(dx, 0, width - 1)];
                s0 += v.aRg; s1 += v.bRg; s2 += v.aBg; s3 += v.bBg;
            }
            for (int x = 0; x < width; ++x) {
                dst2[x] = {
                    float(s0) * invK, float(s1) * invK,
                    float(s2) * invK, float(s3) * invK,
                    midRow[x].edgeW,
                };
                if (x + 1 < width) {
                    const auto &addV = midRow[std::min(width - 1, x + radius + 1)];
                    const auto &subV = midRow[std::max(0, x - radius)];
                    s0 += addV.aRg - subV.aRg;
                    s1 += addV.bRg - subV.bRg;
                    s2 += addV.aBg - subV.aBg;
                    s3 += addV.bBg - subV.bBg;
                }
            }
        }

        const int yOut = yMid - radius;
        if (yOut >= 0 && yOut < height) {
            auto *out = pixels + size_t(yOut) * width;
            const Stage2 *centerRow = buf2.data() + size_t(yOut % k) * width;
            for (int x = 0; x < width; ++x) {
                const float w = centerRow[x].edgeW;
                if (w <= 0.0f) continue;
                float saRg = 0, sbRg = 0, saBg = 0, sbBg = 0;
                for (int dy = -radius; dy <= radius; ++dy) {
                    const auto &v = row2(yOut + dy)[x];
                    saRg += v.aRg; sbRg += v.bRg; saBg += v.aBg; sbBg += v.bBg;
                }
                const float r = out[x][0] * invWhite;
                const float g = out[x][1] * invWhite;
                const float b = out[x][2] * invWhite;
                const float y = 0.25f * r + 0.5f * g + 0.25f * b;
                const float rg = r - g;
                const float bg = b - g;
                const float rgF = (saRg * invK) * y + (sbRg * invK);
                const float bgF = (saBg * invK) * y + (sbBg * invK);
                const float rgOut = rg + (rgF - rg) * w;
                const float bgOut = bg + (bgF - bg) * w;
                const float gn = std::max(0.0f, y - 0.25f * (rgOut + bgOut));
                const float rOut = std::max(0.0f, gn + rgOut) * white;
                const float gOut = gn * white;
                const float bOut = std::max(0.0f, gn + bgOut) * white;
                out[x][0] = static_cast<unsigned short>(std::min(65535.0f, rOut + 0.5f));
                out[x][1] = static_cast<unsigned short>(std::min(65535.0f, gOut + 0.5f));
                out[x][2] = static_cast<unsigned short>(std::min(65535.0f, bOut + 0.5f));
            }
        }
    }
}

} // namespace dng
