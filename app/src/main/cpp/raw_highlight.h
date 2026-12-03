#pragma once

#include <algorithm>
#include <array>
#include <cmath>

namespace dng {

// Estimate the loss of channel information from the sensor sample, before
// lens gain or white balance can make a valid sample look saturated.
inline float clippingWeight(float signal, float white) {
    const float t = std::clamp((signal / white - 0.94f) / 0.055f, 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t);
}

inline void recoverHighlight(unsigned short *pixel, const std::array<float, 3> &wb,
                             const std::array<float, 3> &weight) {
    const float peak = std::max({pixel[0] * wb[0], pixel[1] * wb[1], pixel[2] * wb[2]});
    // One clipped channel can borrow intensity from the others. When two
    // channels have clipped, the remaining channel cannot establish a hue.
    const float second = std::max(std::min(weight[0], weight[1]),
                                  std::min(weight[2], std::max(weight[0], weight[1])));
    for (int c = 0; c < 3; ++c) {
        const float blend = std::max(weight[c], second);
        if (blend <= 0) continue;
        const float value = pixel[c] + (peak / wb[c] - pixel[c]) * blend;
        pixel[c] = static_cast<unsigned short>(std::min(65535.0f, value + 0.5f));
    }
}

} // namespace dng
