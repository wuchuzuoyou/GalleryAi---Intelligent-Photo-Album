#pragma once

namespace dng {

struct ChromaSample {
    float luma, red, blue;
    float filteredRed, filteredBlue;
};

constexpr int chromaRadius = 5;
constexpr int chromaRows = 2 * chromaRadius + 1;

inline float clampUnit(float value) {
    return value < 0 ? 0 : (value > 1 ? 1 : value);
}

inline float chromaNoiseStrength(float shot, float read) {
    return clampUnit((shot * 0.06f + read - 0.000002f) / 0.000006f);
}

inline float edgeWeight(const ChromaSample &center, const ChromaSample &neighbor, float inverseVariance) {
    const float luma = center.luma - neighbor.luma;
    const float red = (center.red - neighbor.red) * 0.5f;
    const float blue = (center.blue - neighbor.blue) * 0.5f;
    const float distance = luma * luma + red * red + blue * blue;
    const float weight = clampUnit(1.0f - distance * inverseVariance);
    return weight * weight;
}

inline float restrictDelta(float strength, float value, float delta) {
    const float limit = delta > 0 ? (65535.0f - value) : value;
    const float magnitude = delta > 0 ? delta : -delta;
    if (magnitude * strength <= limit) return strength;
    return limit / magnitude;
}

// Two separable, edge-weighted passes on R-G and B-G in white-balanced
// linear RGB. Keep the original guide in the scratch rows and reconstruct
// at the original luminance. Scratch must hold chromaRows * width samples.
inline void reduceChromaNoise(unsigned short (*pixels)[4], int width, int height, ChromaSample *scratch,
                              float white, float shot, float read) {
    const float strength = chromaNoiseStrength(shot, read);
    if (!pixels || width < 2 || height < 2 || strength <= 0 || white <= 0) return;

    const float scaledShot = shot * white;
    const float scaledRead = read * white * white + 1.0f;
    const int offsets[] = {-5, -3, -1, 1, 3, 5};
    const float factors[] = {1, 2, 4, 4, 2, 1};
    auto row = [&](int y) { return scratch + (y % chromaRows) * width; };
    auto edgeScale = [&](float luma) { return 1.0f / (49.0f * (scaledShot * luma + scaledRead)); };

    for (int incoming = 0; incoming < height + chromaRadius; ++incoming) {
        if (incoming < height) {
            const auto *input = pixels + static_cast<long long>(incoming) * width;
            auto *current = row(incoming);
            for (int x = 0; x < width; ++x) {
                const auto *rgb = input[x];
                current[x] = {
                    (rgb[0] + 2.0f * rgb[1] + rgb[2]) * 0.25f,
                    float(rgb[0]) - rgb[1], float(rgb[2]) - rgb[1], 0, 0,
                };
            }
            for (int x = 0; x < width; ++x) {
                auto &center = current[x];
                float red = 4.0f * center.red, blue = 4.0f * center.blue, sum = 4.0f;
                const auto inverseVariance = edgeScale(center.luma);
                for (int i = 0; i < 6; ++i) {
                    const int nx = x + offsets[i];
                    if (nx < 0 || nx >= width) continue;
                    const auto &neighbor = current[nx];
                    const float weight = factors[i] * edgeWeight(center, neighbor, inverseVariance);
                    sum += weight;
                    red += weight * neighbor.red;
                    blue += weight * neighbor.blue;
                }
                center.filteredRed = red / sum;
                center.filteredBlue = blue / sum;
            }
        }

        const int y = incoming - chromaRadius;
        if (y < 0) continue;
        auto *output = pixels + static_cast<long long>(y) * width;
        const auto *current = row(y);
        for (int x = 0; x < width; ++x) {
            const auto &center = current[x];
            // Partly or fully clipped highlights are handled by the RAW
            // recovery pass using the original CFA saturation mask.
            const float shadowWeight = clampUnit((0.82f - center.luma / white) / 0.37f);
            if (shadowWeight <= 0) continue;
            float red = 4.0f * center.filteredRed, blue = 4.0f * center.filteredBlue, sum = 4.0f;
            const auto inverseVariance = edgeScale(center.luma);
            for (int i = 0; i < 6; ++i) {
                const int ny = y + offsets[i];
                if (ny < 0 || ny >= height) continue;
                const auto &neighbor = row(ny)[x];
                const float weight = factors[i] * edgeWeight(center, neighbor, inverseVariance);
                sum += weight;
                red += weight * neighbor.filteredRed;
                blue += weight * neighbor.filteredBlue;
            }

            const float redDiff = red / sum - center.red;
            const float blueDiff = blue / sum - center.blue;
            const float green = -0.25f * (redDiff + blueDiff);
            const float delta[] = {redDiff + green, green, blueDiff + green};
            auto *rgb = output[x];
            float blend = strength * shadowWeight;
            for (int ch = 0; ch < 3; ++ch) blend = restrictDelta(blend, rgb[ch], delta[ch]);
            for (int ch = 0; ch < 3; ++ch) {
                rgb[ch] = static_cast<unsigned short>(rgb[ch] + delta[ch] * blend + 0.5f);
            }
        }
    }
}

} // namespace dng
