#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <utility>
#include <vector>

namespace dng {

inline uint32_t big32(const uint8_t *p) {
    return uint32_t(p[0]) << 24 | uint32_t(p[1]) << 16 | uint32_t(p[2]) << 8 | p[3];
}

inline double bigDouble(const uint8_t *p) {
    const uint64_t bits = uint64_t(big32(p)) << 32 | big32(p + 4);
    double value;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

struct GainMap {
    uint32_t top, left, bottom, right, rowPitch, colPitch, rows, cols;
    double spacingV, spacingH, originV, originH;
    std::vector<float> gains;
};

// Stage 2 Bayer images have a single mosaic plane. Row/column pitches allow
// independent correction of each CFA position without assuming a Bayer order.
inline std::vector<GainMap> readBayerGainMaps(const uint8_t *p, size_t length) {
    if (!p || length < 4) return {};
    uint32_t count = big32(p);
    if (count > 64) return {};
    p += 4;
    length -= 4;
    std::vector<GainMap> maps;
    for (uint32_t i = 0; i < count; ++i) {
        if (length < 16) return {};
        const uint32_t id = big32(p);
        const uint32_t version = big32(p + 4);
        const uint32_t size = big32(p + 12);
        p += 16;
        length -= 16;
        if (size > length) return {};
        if (id == 9 && version <= 0x01030000 && size >= 76 &&
            big32(p + 16) == 0 && big32(p + 20) == 1 && big32(p + 72) == 1) {
            GainMap map{
                big32(p), big32(p + 4), big32(p + 8), big32(p + 12),
                big32(p + 24), big32(p + 28), big32(p + 32), big32(p + 36),
                bigDouble(p + 40), bigDouble(p + 48), bigDouble(p + 56), bigDouble(p + 64), {},
            };
            const uint64_t points = uint64_t(map.rows) * map.cols;
            if (map.top < map.bottom && map.left < map.right &&
                map.rowPitch && map.colPitch && points && points == (size - 76) / 4 &&
                (size - 76) % 4 == 0 &&
                std::isfinite(map.spacingV) && map.spacingV > 0 &&
                std::isfinite(map.spacingH) && map.spacingH > 0 &&
                std::isfinite(map.originV) && std::isfinite(map.originH)) {
                map.gains.reserve(points);
                for (size_t j = 0; j < points; ++j) {
                    const uint32_t bits = big32(p + 76 + j * 4);
                    float gain;
                    std::memcpy(&gain, &bits, sizeof(gain));
                    if (!std::isfinite(gain) || gain <= 0) break;
                    map.gains.push_back(gain);
                }
                if (map.gains.size() == points) maps.push_back(std::move(map));
            }
        }
        p += size;
        length -= size;
    }
    return maps;
}

struct GridPosition {
    size_t low, high;
    float fraction;
};

inline GridPosition position(uint32_t pixel, uint32_t extent,
                             double origin, double spacing, uint32_t points) {
    const double index = std::clamp(((pixel + 0.5) / extent - origin) / spacing,
                                    0.0, double(points - 1));
    const auto low = static_cast<size_t>(index);
    return {low, std::min(low + 1, size_t(points - 1)), float(index - low)};
}

template <typename PixelAt>
void applyBayerGainMap(const GainMap &map, uint32_t width, uint32_t height,
                       unsigned white, PixelAt pixelAt) {
    const uint32_t right = std::min(width, map.right);
    const uint32_t bottom = std::min(height, map.bottom);
    if (map.left >= right || map.top >= bottom) return;

    // Column interpolation coordinates are reused across every row.
    std::vector<GridPosition> columns;
    for (uint64_t x = map.left; x < right; x += map.colPitch) {
        columns.push_back(position(x, width, map.originH, map.spacingH, map.cols));
    }
    for (uint64_t y = map.top; y < bottom; y += map.rowPitch) {
        const auto row = position(y, height, map.originV, map.spacingV, map.rows);
        const float *upper = map.gains.data() + row.low * map.cols;
        const float *lower = map.gains.data() + row.high * map.cols;
        uint64_t x = map.left;
        for (const auto &col : columns) {
            const float a = upper[col.low] + (upper[col.high] - upper[col.low]) * col.fraction;
            const float b = lower[col.low] + (lower[col.high] - lower[col.low]) * col.fraction;
            auto &sample = pixelAt(y, x);
            const float value = sample * (a + (b - a) * row.fraction);
            sample = static_cast<unsigned short>(std::min(float(white), value + 0.5f));
            x += map.colPitch;
        }
    }
}

} // namespace dng
