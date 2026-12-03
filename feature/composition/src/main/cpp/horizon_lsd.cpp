#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <queue>
#include <vector>

namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kRadToDeg = 180.0f / kPi;

struct LineFit {
    float angleDeg;      // orientation angle in [-90, 90)
    float length;
    float centerX;
    float meanMag;
};

/**
 * Pure C++17 gradient-orientation region-growing LSD (Line Segment Detector style)
 * on normalized [0, 1] luma grid. Outputs [rollDeg, confidence, verticalSkewDeg].
 */
void EstimateHorizonLs(
    const float* luma,
    int w,
    int h,
    float* outRollDeg,
    float* outConfidence,
    float* outVerticalSkewDeg
) {
    *outRollDeg = 0.0f;
    *outConfidence = 0.0f;
    *outVerticalSkewDeg = 0.0f;

    if (!luma || w < 16 || h < 16) return;
    const int n = w * h;

    // 1. 3x3 box smooth to suppress single-pixel JPEG noise
    std::vector<float> smooth(n, 0.0f);
    for (int y = 1; y < h - 1; ++y) {
        const float* rowM = luma + (y - 1) * w;
        const float* row0 = luma + y * w;
        const float* rowP = luma + (y + 1) * w;
        float* dst = smooth.data() + y * w;
        for (int x = 1; x < w - 1; ++x) {
            dst[x] = (rowM[x - 1] + rowM[x] + rowM[x + 1] +
                      row0[x - 1] + row0[x] + row0[x + 1] +
                      rowP[x - 1] + rowP[x] + rowP[x + 1]) * (1.0f / 9.0f);
        }
    }

    // 2. Gradient magnitude & tangent angle (degrees in [-90, 90))
    std::vector<float> mag(n, 0.0f);
    std::vector<float> gxArr(n, 0.0f);
    std::vector<float> gyArr(n, 0.0f);
    constexpr float kGradThresh = 0.045f;

    std::vector<int> strongPixels;
    strongPixels.reserve(n / 8);

    for (int y = 2; y < h - 2; ++y) {
        const int base = y * w;
        for (int x = 2; x < w - 2; ++x) {
            const int idx = base + x;
            const float gx = smooth[idx + 1] - smooth[idx - 1];
            const float gy = smooth[idx + w] - smooth[idx - w];
            const float m = std::sqrt(gx * gx + gy * gy);
            gxArr[idx] = gx;
            gyArr[idx] = gy;
            mag[idx] = m;
            if (m >= kGradThresh) {
                strongPixels.push_back(idx);
            }
        }
    }

    if (strongPixels.size() < 12) return;

    // Sort strongest edge seeds descending for deterministic region growing
    std::sort(strongPixels.begin(), strongPixels.end(), [&](int a, int b) {
        return mag[a] > mag[b];
    });

    // 3. Connected line-support region growing with 18-deg angle tolerance
    const float kCosTol = std::cos(18.0f * kPi / 180.0f);
    std::vector<uint8_t> visited(n, 0);
    std::vector<int> q;
    q.reserve(512);

    const int minSegLen = std::max(12, static_cast<int>(std::min(w, h) * 0.10f));
    const float minSegLenSq = static_cast<float>(minSegLen * minSegLen);

    // 0.25 deg resolution histogram in [-45, +45)
    constexpr int kBins = 360;
    constexpr float kBinStep = 90.0f / kBins;
    std::vector<float> hist(kBins, 0.0f);
    float totalEnergy = 0.0f;

    std::vector<float> leftVertAngles;
    std::vector<float> rightVertAngles;

    for (int seedIdx : strongPixels) {
        if (visited[seedIdx]) continue;
        visited[seedIdx] = 1;

        const float seedMag = mag[seedIdx];
        const float seedUx = gxArr[seedIdx] / seedMag;
        const float seedUy = gyArr[seedIdx] / seedMag;

        q.clear();
        q.push_back(seedIdx);

        double sumW = 0.0;
        double sumX = 0.0, sumY = 0.0;
        double sumXX = 0.0, sumXY = 0.0, sumYY = 0.0;
        double avgGx = seedUx, avgGy = seedUy;

        size_t head = 0;
        while (head < q.size() && q.size() < 1200) {
            const int cur = q[head++];
            const int cx = cur % w;
            const int cy = cur / w;
            const float cw = mag[cur];

            sumW += cw;
            sumX += cw * cx;
            sumY += cw * cy;
            sumXX += cw * cx * cx;
            sumXY += cw * cx * cy;
            sumYY += cw * cy * cy;

            const double nNorm = std::sqrt(avgGx * avgGx + avgGy * avgGy);
            const float refUx = nNorm > 1e-6 ? static_cast<float>(avgGx / nNorm) : seedUx;
            const float refUy = nNorm > 1e-6 ? static_cast<float>(avgGy / nNorm) : seedUy;

            for (int dy = -1; dy <= 1; ++dy) {
                const int ny = cy + dy;
                if (ny < 2 || ny >= h - 2) continue;
                for (int dx = -1; dx <= 1; ++dx) {
                    if (dx == 0 && dy == 0) continue;
                    const int nx = cx + dx;
                    if (nx < 2 || nx >= w - 2) continue;
                    const int nIdx = ny * w + nx;
                    if (visited[nIdx]) continue;
                    const float nm = mag[nIdx];
                    if (nm < kGradThresh) continue;

                    const float dot = (gxArr[nIdx] * refUx + gyArr[nIdx] * refUy) / nm;
                    if (dot >= kCosTol) {
                        visited[nIdx] = 1;
                        q.push_back(nIdx);
                        avgGx += gxArr[nIdx] / nm * 0.25;
                        avgGy += gyArr[nIdx] / nm * 0.25;
                    }
                }
            }
        }

        if (q.size() < static_cast<size_t>(minSegLen) || sumW <= 1e-5) continue;

        const double meanX = sumX / sumW;
        const double meanY = sumY / sumW;
        const double cxx = sumXX / sumW - meanX * meanX;
        const double cyy = sumYY / sumW - meanY * meanY;
        const double cxy = sumXY / sumW - meanX * meanY;

        // Major eigenvalue -> length proxy (4 * sqrt(lambda1))
        const double trace = cxx + cyy;
        const double diff = cxx - cyy;
        const double disc = std::sqrt(diff * diff + 4.0 * cxy * cxy);
        const double lambda1 = 0.5 * (trace + disc);
        const double lambda2 = std::max(0.0, 0.5 * (trace - disc));
        const double segLenSq = 16.0 * lambda1;
        // Linearity filter: elongated thin edges have lambda1 >> lambda2
        if (segLenSq < minSegLenSq || lambda1 < 6.0 * (lambda2 + 0.25)) continue;

        const float segLen = static_cast<float>(std::sqrt(segLenSq));
        // Principal axis angle in [-90, 90)
        double rad = 0.5 * std::atan2(2.0 * cxy, cxx - cyy);
        float rawDeg = static_cast<float>(rad * kRadToDeg);

        // Track near-vertical architectural segments for convergence (Pitch / Keystone) check
        if (std::abs(std::abs(rawDeg) - 90.0f) <= 18.0f) {
            float signedVert = rawDeg > 0.0f ? (rawDeg - 90.0f) : (rawDeg + 90.0f);
            if (meanX < w * 0.45) leftVertAngles.push_back(signedVert);
            else if (meanX > w * 0.55) rightVertAngles.push_back(signedVert);
        }

        // Fold modulo 90 into [-45, +45) for Roll voting
        float roll = std::fmod(rawDeg, 90.0f);
        if (roll < 0.0f) roll += 90.0f;
        if (roll >= 45.0f) roll -= 90.0f;

        const float vote = segLen * static_cast<float>(sumW / q.size());
        int bin = static_cast<int>((roll + 45.0f) / kBinStep);
        bin = std::clamp(bin, 0, kBins - 1);
        hist[bin] += vote;
        totalEnergy += vote;
    }

    if (totalEnergy <= 1e-4f) return;

    // 4. Smooth histogram & pick peak with +/- 1.5 deg energy accumulation
    std::vector<float> smoothHist(kBins, 0.0f);
    for (int b = 0; b < kBins; ++b) {
        smoothHist[b] = hist[(b - 2 + kBins) % kBins] * 0.1f +
                        hist[(b - 1 + kBins) % kBins] * 0.2f +
                        hist[b] * 0.4f +
                        hist[(b + 1) % kBins] * 0.2f +
                        hist[(b + 2) % kBins] * 0.1f;
    }

    int bestBin = 0;
    for (int b = 1; b < kBins; ++b) {
        if (smoothHist[b] > smoothHist[bestBin]) bestBin = b;
    }

    float wSum = 0.0f;
    float angSum = 0.0f;
    for (int d = -6; d <= 6; ++d) {
        const int b = (bestBin + d + kBins) % kBins;
        const float weight = hist[b];
        wSum += weight;
        angSum += weight * (-45.0f + (bestBin + d + 0.5f) * kBinStep);
    }

    float refinedDeg = wSum > 1e-5f ? (angSum / wSum) : (-45.0f + (bestBin + 0.5f) * kBinStep);
    if (refinedDeg > 45.0f) refinedDeg -= 90.0f;
    if (refinedDeg <= -45.0f) refinedDeg += 90.0f;

    *outRollDeg = std::abs(refinedDeg) < 0.25f ? 0.0f : refinedDeg;
    *outConfidence = std::clamp(wSum / totalEnergy, 0.0f, 1.0f);

    if (!leftVertAngles.empty() && !rightVertAngles.empty()) {
        std::sort(leftVertAngles.begin(), leftVertAngles.end());
        std::sort(rightVertAngles.begin(), rightVertAngles.end());
        float medL = leftVertAngles[leftVertAngles.size() / 2];
        float medR = rightVertAngles[rightVertAngles.size() / 2];
        *outVerticalSkewDeg = medL - medR;
    }
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_galleryai_composition_geometry_NativeHorizonBridge_nativeEstimateLs(
    JNIEnv* env,
    jclass,
    jfloatArray lumaArray,
    jint width,
    jint height,
    jfloatArray outArray
) {
    if (!lumaArray || !outArray) return JNI_FALSE;
    jsize len = env->GetArrayLength(lumaArray);
    if (len < width * height || env->GetArrayLength(outArray) < 3) return JNI_FALSE;

    jfloat* luma = env->GetFloatArrayElements(lumaArray, nullptr);
    if (!luma) return JNI_FALSE;

    float roll = 0.0f, conf = 0.0f, vSkew = 0.0f;
    EstimateHorizonLs(luma, width, height, &roll, &conf, &vSkew);
    env->ReleaseFloatArrayElements(lumaArray, luma, JNI_ABORT);

    jfloat res[3] = {roll, conf, vSkew};
    env->SetFloatArrayRegion(outArray, 0, 3, res);
    return conf > 0.0f ? JNI_TRUE : JNI_FALSE;
}
