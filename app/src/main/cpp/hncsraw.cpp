#include <jni.h>
#include <cmath>
#include <cstring>
#include <vector>
#include <algorithm>
#include <mutex>
#include <thread>
#include <android/bitmap.h>
#include "libraw/libraw.h"
#include "dng_gain_map.h"
#include "raw_highlight.h"
#include "raw_chroma_noise.h"
#include "raw_edge_chroma.h"
#include "raw_downscale.h"
#include "film_fast.h"

namespace {
class FilmRaw : public LibRaw {
public:
    void readDngNoiseProfile() {
        // LibRaw exposes unhandled TIFF tags while it reads the file headers.
        set_exifparser_handler([](void *context, int tag, int type, int count, unsigned order,
                                  void *stream, INT64) {
            auto &raw = *static_cast<FilmRaw *>(context);
            if ((tag & 0xffff) != 51041 || (tag >> 20) == 0 || type != 12 ||
                (count != 2 && count != 6) || raw.hasNoiseProfile ||
                (order != 0x4949 && order != 0x4d4d)) return;
            uint8_t bytes[6 * 8];
            auto &input = *static_cast<LibRaw_abstract_datastream *>(stream);
            if (input.read(bytes, 1, count * 8) != count * 8) return;
            float peak[2]{};
            for (int i = 0; i < count; ++i) {
                uint64_t bits = 0;
                for (int j = 0; j < 8; ++j) {
                    const int offset = order == 0x4949 ? 7 - j : j;
                    bits = (bits << 8) | bytes[i * 8 + offset];
                }
                double value;
                std::memcpy(&value, &bits, sizeof(value));
                if (!std::isfinite(value) || value < 0 || value > 0.1) return;
                peak[i % 2] = std::max(peak[i % 2], static_cast<float>(value));
            }
            raw.noiseShot = peak[0];
            raw.noiseRead = peak[1];
            raw.hasNoiseProfile = true;
        }, this);
    }

    void enableNeutralDemosaic(bool applyLensCorrection) {
        if (imgdata.idata.filters <= 1000 || imgdata.idata.colors != 3 ||
            !imgdata.rawdata.raw_image || imgdata.params.half_size) return;
        applyLens = applyLensCorrection;
        if (applyLens && imgdata.idata.dng_version) {
            const auto &data = imgdata.color.dng_levels.rawopcodes[1];
            maps = dng::readBayerGainMaps(static_cast<const uint8_t *>(data.data), data.len);
        } else {
            maps.clear();
        }
        const auto &camMul = imgdata.color.cam_mul;
        if (std::isfinite(camMul[1]) && camMul[1] > 0) {
            for (int c = 0; c < 3; ++c) {
                const float gain = camMul[c] / camMul[1];
                if (!std::isfinite(gain) || gain < 0.125f || gain > 8.0f) break;
                wb[c] = gain;
                hasWhiteBalance = c == 2;
            }
        }
        if (maps.empty() && !hasWhiteBalance) return;
        if (applyLens) {
            const float iso = imgdata.other.iso_speed;
            if (!hasNoiseProfile && std::isfinite(iso) && iso >= 800) {
                const float gain = std::min(iso / 800.0f, 5.0f);
                noiseShot = 0.00018f * gain;
                noiseRead = 0.0000005f * gain;
            }
        }
        callbacks.pre_scalecolors_cb = [](void *context) {
            auto &raw = *static_cast<FilmRaw *>(static_cast<LibRaw *>(context));
            raw.correctMosaic();
        };
        callbacks.post_interpolate_cb = [](void *context) {
            auto &raw = *static_cast<FilmRaw *>(static_cast<LibRaw *>(context));
            raw.finishDemosaic();
        };
    }

    float linearHeadroom() const { return headroom; }

private:
    using ClipWeights = std::array<uint8_t, 3>;
    std::vector<dng::GainMap> maps;
    std::vector<ClipWeights> clipping;
    std::array<float, 3> wb{1, 1, 1};
    std::array<float, 3> demosaicGain{1, 1, 1};
    std::array<float, 3> cameraGain{1, 1, 1};
    bool applyLens = false;
    bool hasWhiteBalance = false;
    bool balancedMosaic = false;
    bool hasNoiseProfile = false;
    float headroom = 1.0f;
    float balancedWhite = 0.0f;
    float noiseShot = 0.0f;
    float noiseRead = 0.0f;

    void correctMosaic() {
        auto &image = imgdata;
        const unsigned width = image.sizes.width;
        const unsigned height = image.sizes.height;
        const unsigned white = image.color.maximum;
        if (!image.image || !width || !height ||
            image.sizes.iwidth != width || image.sizes.iheight != height ||
            !white || white > 65535) return;

        // The four usual CFA gain maps are disjoint. Bound the product
        // per CFA parity so one map cannot consume another channel's headroom.
        std::array<float, 4> peak{1, 1, 1, 1};
        for (const auto &map : maps) {
            const float gain = std::max(1.0f, *std::max_element(map.gains.begin(), map.gains.end()));
            for (int parity = 0; parity < 4; ++parity) {
                if (!(map.rowPitch & 1) && (map.top & 1) != unsigned(parity / 2)) continue;
                if (!(map.colPitch & 1) && (map.left & 1) != unsigned(parity % 2)) continue;
                peak[parity] *= gain;
            }
        }
        const float mapHeadroom = *std::max_element(peak.begin(), peak.end());
        if (!std::isfinite(mapHeadroom) || mapHeadroom > 32.0f) return;
        const auto limits = std::minmax_element(wb.begin(), wb.end());
        if (hasWhiteBalance) {
            // AHD compares channel differences and Lab distances as it chooses
            // interpolation directions. Neutral edges must be neutral here.
            for (int c = 0; c < 3; ++c) {
                demosaicGain[c] = wb[c] / *limits.second;
                cameraGain[c] = *limits.first / wb[c];
            }
            balancedMosaic = true;
        }
        headroom = mapHeadroom * (balancedMosaic ? *limits.second / *limits.first : 1.0f);
        // White-balanced samples and highlight recovery fit within mapHeadroom.
        // Reserve the larger camera-space headroom only at the output boundary.
        balancedWhite = 65535.0f / mapHeadroom;
        const float encode = 65535.0f / (white * mapHeadroom);
        const size_t maskWidth = (width + 1) / 2;
        if (applyLens && hasWhiteBalance) clipping.resize(maskWidth * ((height + 1) / 2));
        auto &black = image.color.cblack;
        const unsigned blackRows = black[4];
        const unsigned blackCols = black[5];
        bool anyClipped = false;
        for (unsigned y = 0; y < height; ++y) {
            for (unsigned x = 0; x < width; ++x) {
                const int c = COLOR(y, x);
                const int channel = c == 3 ? 1 : c;
                auto &sample = image.image[size_t(y) * width + x][c];
                // LibRaw may defer part of a repeating black-level pattern
                // to scale_colors. Subtract it in sensor units before gain.
                const unsigned residual = black[c] + (blackRows && blackCols && size_t(blackRows) * blackCols <= 4096
                    ? black[6 + (y % blackRows) * blackCols + (x % blackCols)] : 0);
                const unsigned signal = sample > residual ? sample - residual : 0;
                if (!clipping.empty() && signal > white * 0.94f) {
                    auto &weight = clipping[size_t(y / 2) * maskWidth + x / 2][channel];
                    const auto value = static_cast<uint8_t>(dng::clippingWeight(signal, white) * 255 + 0.5f);
                    weight = std::max(weight, value);
                    anyClipped |= weight != 0;
                }
                sample = static_cast<unsigned short>(
                    std::min(65535.0f, std::min(signal, white) * encode * demosaicGain[channel] + 0.5f));
            }
        }
        if (!anyClipped) clipping.clear();
        for (const auto &map : maps) {
            dng::applyBayerGainMap(map, width, height, 65535, [&](int y, int x) -> unsigned short & {
                return image.image[size_t(y) * width + x][COLOR(y, x)];
            });
        }
        std::fill_n(black, 6, 0);
        image.color.maximum = 65535;
    }

    void finishDemosaic() {
        if (!balancedMosaic || imgdata.idata.colors != 3) return;
        // LibRaw normally runs this after interpolation, but registering a
        // post-interpolation callback takes that branch out of the pipeline.
        // Filter R-G and B-G once in white-balanced space, before film curves.
        imgdata.params.med_passes = 1;
        median_filter();
        dng::suppressEdgeChromaFringe(imgdata.image, imgdata.sizes.width, imgdata.sizes.height, balancedWhite);
        if (applyLens) {
            if (dng::chromaNoiseStrength(noiseShot, noiseRead) > 0) {
                const int width = imgdata.sizes.width;
                const int height = imgdata.sizes.height;
                std::vector<dng::ChromaSample> rows(size_t(dng::chromaRows) * width);
                dng::reduceChromaNoise(imgdata.image, width, height, rows.data(),
                                       balancedWhite, noiseShot, noiseRead);
            }
            restoreHighlights();
        }
        // Keep the JNI contract in camera RGB. DCP calibration applies the
        // white balance when it converts these pixels into the working gamut.
        const size_t count = size_t(imgdata.sizes.width) * imgdata.sizes.height;
        for (size_t i = 0; i < count; ++i) {
            for (int ch = 0; ch < 3; ++ch) {
                auto &value = imgdata.image[i][ch];
                value = static_cast<unsigned short>(value * cameraGain[ch] + 0.5f);
            }
        }
    }

    void restoreHighlights() {
        if (clipping.empty()) return;
        const int width = imgdata.sizes.width;
        const int height = imgdata.sizes.height;
        const int maskWidth = (width + 1) / 2;
        const int maskHeight = (height + 1) / 2;
        // Interpolate between block centers to avoid imprinting the 2x2
        // Bayer pattern on highlight boundaries.
        for (int y = 0; y < height; ++y) {
            const int row = y / 2;
            const int otherRow = std::clamp(row + (y % 2 ? 1 : -1), 0, maskHeight - 1);
            for (int x = 0; x < width; ++x) {
                const int col = x / 2;
                const int otherCol = std::clamp(col + (x % 2 ? 1 : -1), 0, maskWidth - 1);
                const auto &a = clipping[size_t(row) * maskWidth + col];
                const auto &b = clipping[size_t(row) * maskWidth + otherCol];
                const auto &c = clipping[size_t(otherRow) * maskWidth + col];
                const auto &d = clipping[size_t(otherRow) * maskWidth + otherCol];
                if (a == ClipWeights{} && b == ClipWeights{} &&
                    c == ClipWeights{} && d == ClipWeights{}) continue;
                std::array<float, 3> weight;
                for (int ch = 0; ch < 3; ++ch) {
                    weight[ch] = (9 * a[ch] + 3 * b[ch] + 3 * c[ch] + d[ch]) / (16.0f * 255.0f);
                }
                dng::recoverHighlight(imgdata.image[size_t(y) * width + x], {1, 1, 1}, weight);
            }
        }
        clipping.clear();
    }
};
} // namespace

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_galleryai_hncs_HncsRaw_readRawFocalLengths(JNIEnv *env, jobject, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return nullptr;
    LibRaw raw;
    const int status = raw.open_file(path);
    env->ReleaseStringUTFChars(jpath, path);
    if (status != LIBRAW_SUCCESS) return nullptr;
    const jfloat values[] = {
        static_cast<jfloat>(raw.imgdata.lens.FocalLengthIn35mmFormat), raw.imgdata.other.focal_len,
    };
    auto result = env->NewFloatArray(2);
    if (result) env->SetFloatArrayRegion(result, 0, 2, values);
    return result;
}

// 与 PC 基准链路对齐的参数:rawpy.postprocess(use_camera_wb=True, output_bps=8,
// no_auto_bright=False) —— 仅显式 use_camera_wb=1,其余沿用 libraw 默认
// (8bit sRGB 输出、AHD 去马赛克、no_auto_bright=0、user_flip=-1)。
// 对拍结论:F:/HNCS/phonetest/解码对拍报告.md(E2E 50MP max diff=6)。

// ---------------------------------------------------------------------------

// 解码 DNG 并按长边降采样,返回 RGBA 字节流(Bitmap ARGB_8888 内存序)。
// 降采样在 native 侧完成,Java 堆只承载最终小图,规避 50MP OOM。
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_galleryai_hncs_HncsRaw_decodeDngScaled(JNIEnv *env, jobject,
                                           jstring jpath, jint longEdge, jintArray jdims) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    LibRaw pr;
    pr.imgdata.params.use_camera_wb = 1;
    int ret = pr.open_file(path);
    env->ReleaseStringUTFChars(jpath, path);
    if (ret != LIBRAW_SUCCESS) return nullptr;
    ret = pr.unpack();
    if (ret != LIBRAW_SUCCESS) return nullptr;
    ret = pr.dcraw_process();
    if (ret != LIBRAW_SUCCESS) return nullptr;
    int err = 0;
    libraw_processed_image_t *img = pr.dcraw_make_mem_image(&err);
    if (!img || img->type != LIBRAW_IMAGE_BITMAP || img->colors != 3) {
        if (img) LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }
    int sw = img->width, sh = img->height;
    int edge = longEdge > 0 ? longEdge : 2400;
    float scale = (float) edge / (sw > sh ? sw : sh);
    if (scale > 1.0f) scale = 1.0f;
    int dw = (int) (sw * scale + 0.5f), dh = (int) (sh * scale + 0.5f);
    if (dw < 1) dw = 1;
    if (dh < 1) dh = 1;

    std::vector<unsigned char> small((long) dw * dh * 3);
    hncs::downscaleRGB<unsigned char>(img->data, sw, sh, small.data(), dw, dh, 255);
    LibRaw::dcraw_clear_mem(img);

    jbyteArray out = env->NewByteArray((jsize) ((long) dw * dh * 4));
    if (!out) return nullptr;
    jbyte *argb = env->GetByteArrayElements(out, nullptr);
    for (long k = 0; k < (long) dw * dh; k++) {
        long s = k * 3, d = k * 4;
        argb[d]     = small[s];          // R(Bitmap ARGB_8888 内存序 = RGBA)
        argb[d + 1] = small[s + 1];      // G
        argb[d + 2] = small[s + 2];      // B
        argb[d + 3] = (jbyte) 0xFF;
    }
    env->ReleaseByteArrayElements(out, argb, 0);
    jint dims[2] = {dw, dh};
    env->SetIntArrayRegion(jdims, 0, 2, dims);
    return out;
}

// 全分辨率解码,经 AndroidBitmap_lockPixels 直接写入 Bitmap 原生像素缓冲
// (50MP ARGB 位图在 native 堆,Java 堆零压力)。返回 0 成功,-1 失败。
static int decodeFullCommon(JNIEnv *env, jstring jpath, jintArray jdims,
                            jobject bitmap) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    LibRaw pr;
    pr.imgdata.params.use_camera_wb = 1;
    int ret = pr.open_file(path);
    env->ReleaseStringUTFChars(jpath, path);
    if (ret != LIBRAW_SUCCESS) return -1;
    if (pr.unpack() != LIBRAW_SUCCESS) return -1;
    if (pr.dcraw_process() != LIBRAW_SUCCESS) return -1;
    int err = 0;
    libraw_processed_image_t *img = pr.dcraw_make_mem_image(&err);
    if (!img || img->type != LIBRAW_IMAGE_BITMAP || img->colors != 3) {
        if (img) LibRaw::dcraw_clear_mem(img);
        return -1;
    }
    int sw = img->width, sh = img->height;
    jint dims[2] = {sw, sh};
    env->SetIntArrayRegion(jdims, 0, 2, dims);

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        (int) info.width != sw || (int) info.height != sh ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        LibRaw::dcraw_clear_mem(img);
        return -1;
    }
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LibRaw::dcraw_clear_mem(img);
        return -1;
    }
    unsigned char *dst = (unsigned char *) pixels;
    const unsigned char *src = img->data;
    long n = (long) sw * sh;
    for (long k = 0; k < n; k++) {
        long s = k * 3, d = k * 4;
        dst[d]     = src[s];      // R(Bitmap ARGB_8888 内存序 = RGBA)
        dst[d + 1] = src[s + 1];  // G
        dst[d + 2] = src[s + 2];  // B
        dst[d + 3] = 0xFF;
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    LibRaw::dcraw_clear_mem(img);
    return 0;
}

// 全分辨率解码一步到位:native 内创建 ARGB_8888 Bitmap 并填充(Java 堆零压力),
// 规避「unpack 阶段尺寸 vs dcraw_process 转正后尺寸」的方向翻转不一致问题。
// 成功返回 Bitmap 引用,失败返回 nullptr。
extern "C" JNIEXPORT jobject JNICALL
Java_com_galleryai_hncs_HncsRaw_decodeDngFull(JNIEnv *env, jobject, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    LibRaw pr;
    pr.imgdata.params.use_camera_wb = 1;
    int ret = pr.open_file(path);
    env->ReleaseStringUTFChars(jpath, path);
    if (ret != LIBRAW_SUCCESS) return nullptr;
    if (pr.unpack() != LIBRAW_SUCCESS) return nullptr;
    if (pr.dcraw_process() != LIBRAW_SUCCESS) return nullptr;
    int err = 0;
    libraw_processed_image_t *img = pr.dcraw_make_mem_image(&err);
    if (!img || img->type != LIBRAW_IMAGE_BITMAP || img->colors != 3) {
        if (img) LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }
    int sw = img->width, sh = img->height;

    jclass bmpClass = env->FindClass("android/graphics/Bitmap");
    jclass cfgClass = env->FindClass("android/graphics/Bitmap$Config");
    if (!bmpClass || !cfgClass) {
        LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }
    jmethodID create = env->GetStaticMethodID(bmpClass, "createBitmap",
        "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
    jfieldID argb = env->GetStaticFieldID(cfgClass, "ARGB_8888",
        "Landroid/graphics/Bitmap$Config;");
    if (!create || !argb) {
        LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }
    jobject config = env->GetStaticObjectField(cfgClass, argb);
    jobject bitmap = env->CallStaticObjectMethod(bmpClass, create, sw, sh, config);
    if (env->ExceptionCheck() || !bitmap) {
        env->ExceptionClear();
        LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        (int) info.width != sw || (int) info.height != sh ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }
    unsigned char *dst = (unsigned char *) pixels;
    const unsigned char *src = img->data;
    long n = (long) sw * sh;
    for (long k = 0; k < n; k++) {
        long s = k * 3, d = k * 4;
        dst[d]     = src[s];      // R(Bitmap ARGB_8888 内存序 = RGBA)
        dst[d + 1] = src[s + 1];  // G
        dst[d + 2] = src[s + 2];  // B
        dst[d + 3] = 0xFF;
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    LibRaw::dcraw_clear_mem(img);
    return bitmap;
}

// ---------------------------------------------------------------------------
// 线性 RAW 解码（v4.12.0 RAW 胶片链路的入口）
//
// 与 decodeDngFull 的区别是**不解显影**：输出相机空间的 16bit RGB，既不乘白平衡、
// 也不过色彩矩阵、不自动提亮、不套 gamma。这是双 DCP 校准唯一合法的输入。
//
// 参数逐项对齐 rawpy（AnythingFuji 母本）：
//   postprocess(demosaic_algorithm=AHD, gamma=(1,1), no_auto_bright=True,
//               output_bps=16, user_wb=(1,1,1,1), output_color=ColorSpace.raw,
//               adjust_maximum_thr=0.0)
// 对应 LibRaw：output_color=0 / user_mul 全 1 / gamm 全 1 / no_auto_bright=1 /
//              output_bps=16 / user_qual=3 / adjust_maximum_thr=0。
//
// 返回：uint16 交错 RGB（w*h*3），长边超过 longEdge 时在 native 做抗混叠降采样
//      （2x2 盒式 + Lanczos-3，见 downscaleRGB；longEdge<=0 表示全分辨率）。jdims 回填 w,h；jmeta 回填
//      [cam_mul0..3, black, white, flip, colors, baselineExposure, linearHeadroom, ev100]。
// 失败返回 nullptr（Java 侧抛"解码失败"）。
namespace {
// BF547 samples a lattice in sensor coordinates. Undo LibRaw's display orientation
// while reading each window, without copying or rotating the full image.
void sampleM9Awb(JNIEnv *env, jobjectArray out, const unsigned short *rgb,
                 int width, int height, int flip) {
    if (!rgb || width <= 0 || height <= 0) return;
    const int sensorWidth = (flip & 4) ? height : width;
    const int sensorHeight = (flip & 4) ? width : height;
    const double sx = sensorWidth / 2608.0, sy = sensorHeight / 1736.0;
    const int wx = std::clamp((int) std::nearbyint(4 * sx), 1, sensorWidth);
    const int wy = std::clamp((int) std::nearbyint(4 * sy), 1, sensorHeight);
    std::vector<jshort> samples(19 * 29 * 2 * wx * wy * 3);
    auto sample = samples.begin();
    for (int i = 1; i <= 19; ++i) {
        const int y0 = std::clamp((int) std::nearbyint((-17 + 87 * i) * sy), 0, sensorHeight - wy);
        for (int j = 1; j <= 29; ++j) {
            for (int blue = 0; blue < 2; ++blue) {
                const int x0 = std::clamp((int) std::nearbyint((-15 - blue + 87 * j) * sx), 0, sensorWidth - wx);
                for (int y = y0; y < y0 + wy; ++y) {
                    for (int x = x0; x < x0 + wx; ++x) {
                        int row = (flip & 2) ? sensorHeight - 1 - y : y;
                        int col = (flip & 1) ? sensorWidth - 1 - x : x;
                        if (flip & 4) std::swap(row, col);
                        const auto *pixel = rgb + (row * (size_t) width + col) * 3;
                        sample = std::copy_n(pixel, 3, sample);
                    }
                }
            }
        }
    }
    auto windows = env->NewShortArray((jsize) samples.size());
    if (!windows) return;
    env->SetShortArrayRegion(windows, 0, (jsize) samples.size(), samples.data());
    env->SetObjectArrayElement(out, 0, windows);
    env->DeleteLocalRef(windows);
}

void sampleTyp240Awb(JNIEnv *env, jobjectArray out, const unsigned short *rgb,
                     int width, int height, int flip) {
    if (!rgb || width <= 0 || height <= 0) return;
    const int sensorWidth = (flip & 4) ? height : width;
    const int sensorHeight = (flip & 4) ? width : height;
    const double sx = sensorWidth / 2992.0;
    const double sy = sensorHeight / 2000.0;
    const int wx = std::clamp(static_cast<int>(std::nearbyint(8 * sx)), 1, sensorWidth);
    const int wy = std::clamp(static_cast<int>(std::nearbyint(8 * sy)), 1, sensorHeight);
    std::vector<jshort> samples(900 * wx * wy * 3);
    auto sample = samples.begin();
    for (int i = 0; i < 30; ++i) {
        const int y0 = std::clamp(static_cast<int>(std::nearbyint((183 + 56 * i) * sy)), 0, sensorHeight - wy);
        for (int j = 0; j < 30; ++j) {
            const int x0 = std::clamp(static_cast<int>(std::nearbyint((128 + 94 * j) * sx)), 0, sensorWidth - wx);
            for (int y = y0; y < y0 + wy; ++y) {
                for (int x = x0; x < x0 + wx; ++x) {
                    int row = (flip & 2) ? sensorHeight - 1 - y : y;
                    int col = (flip & 1) ? sensorWidth - 1 - x : x;
                    if (flip & 4) std::swap(row, col);
                    sample = std::copy_n(rgb + (row * static_cast<size_t>(width) + col) * 3, 3, sample);
                }
            }
        }
    }
    auto windows = env->NewShortArray(static_cast<jsize>(samples.size()));
    if (!windows) return;
    env->SetShortArrayRegion(windows, 0, static_cast<jsize>(samples.size()), samples.data());
    env->SetObjectArrayElement(out, 1, windows);
    env->DeleteLocalRef(windows);
}

// Leica M10-R AWB samples a 64x64 grid covering the full sensor frame.
// Capping each cell at 8x8 evenly spaced samples matches full-block means
// while keeping the JNI buffer <= 1.5 MB even on 50MP+ sensors.
void sampleM10rAwb(JNIEnv *env, jobjectArray out, const unsigned short *rgb,
                   int width, int height, int flip) {
    if (!rgb || width <= 0 || height <= 0) return;
    const int sensorWidth = (flip & 4) ? height : width;
    const int sensorHeight = (flip & 4) ? width : height;
    const int wy = std::clamp(sensorHeight / 64, 1, sensorHeight);
    const int wx = std::clamp(sensorWidth / 64, 1, sensorWidth);
    const int ny = std::min(wy, 8);
    const int nx = std::min(wx, 8);
    std::vector<jshort> samples(static_cast<size_t>(4096) * ny * nx * 3);
    auto sample = samples.begin();
    for (int i = 0; i < 64; ++i) {
        const int y0 = std::clamp((i * sensorHeight) / 64, 0, std::max(0, sensorHeight - wy));
        for (int j = 0; j < 64; ++j) {
            const int x0 = std::clamp((j * sensorWidth) / 64, 0, std::max(0, sensorWidth - wx));
            for (int syIdx = 0; syIdx < ny; ++syIdx) {
                const int y = y0 + (syIdx * wy) / ny;
                const int baseRow = (flip & 2) ? sensorHeight - 1 - y : y;
                for (int sxIdx = 0; sxIdx < nx; ++sxIdx) {
                    const int x = x0 + (sxIdx * wx) / nx;
                    int row = baseRow;
                    int col = (flip & 1) ? sensorWidth - 1 - x : x;
                    if (flip & 4) std::swap(row, col);
                    sample = std::copy_n(rgb + (row * static_cast<size_t>(width) + col) * 3, 3, sample);
                }
            }
        }
    }
    auto windows = env->NewShortArray(static_cast<jsize>(samples.size()));
    if (!windows) return;
    env->SetShortArrayRegion(windows, 0, static_cast<jsize>(samples.size()), samples.data());
    env->SetObjectArrayElement(out, 2, windows);
    env->DeleteLocalRef(windows);
}

void fillThumbExif(LibRaw &pr, double &aperture, double &shutter, double &iso) {
    if (aperture > 0 && shutter > 0 && iso > 0) return;
    if (pr.unpack_thumb() != LIBRAW_SUCCESS) return;
    const auto &th = pr.imgdata.thumbnail;
    if (th.tformat != LIBRAW_THUMBNAIL_JPEG || !th.thumb || th.tlength < 16) return;
    const auto *buf = reinterpret_cast<const unsigned char *>(th.thumb);
    const size_t len = static_cast<size_t>(th.tlength);
    if (buf[0] != 0xFF || buf[1] != 0xD8) return;
    size_t pos = 2;
    while (pos + 4 <= len) {
        if (buf[pos] != 0xFF) break;
        const unsigned char marker = buf[pos + 1];
        if (marker == 0xD9 || marker == 0xDA) break;
        if (marker == 0x00 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
            pos += 2;
            continue;
        }
        const size_t segLen = (static_cast<size_t>(buf[pos + 2]) << 8) | buf[pos + 3];
        if (segLen < 2 || pos + 2 + segLen > len) break;
        if (marker == 0xE1 && segLen >= 16 && std::memcmp(buf + pos + 4, "Exif\0\0", 6) == 0) {
            const unsigned char *tiff = buf + pos + 10;
            const size_t tlen = segLen - 8;
            const bool le = (tiff[0] == 'I' && tiff[1] == 'I');
            const bool be = (tiff[0] == 'M' && tiff[1] == 'M');
            if (!le && !be) break;
            auto u16 = [&](size_t o) -> uint16_t {
                return le ? static_cast<uint16_t>(tiff[o] | (tiff[o + 1] << 8))
                          : static_cast<uint16_t>((tiff[o] << 8) | tiff[o + 1]);
            };
            auto u32 = [&](size_t o) -> uint32_t {
                return le ? (uint32_t(tiff[o]) | (uint32_t(tiff[o + 1]) << 8) |
                             (uint32_t(tiff[o + 2]) << 16) | (uint32_t(tiff[o + 3]) << 24))
                          : ((uint32_t(tiff[o]) << 24) | (uint32_t(tiff[o + 1]) << 16) |
                             (uint32_t(tiff[o + 2]) << 8) | uint32_t(tiff[o + 3]));
            };
            if (u16(2) != 42) break;
            const size_t ifd0 = u32(4);
            if (ifd0 + 2 > tlen) break;
            const uint16_t n0 = u16(ifd0);
            size_t exifIfd = 0;
            for (uint16_t i = 0; i < n0 && ifd0 + 2 + (i + 1) * 12 <= tlen; ++i) {
                const size_t e = ifd0 + 2 + i * 12;
                if (u16(e) == 0x8769) {
                    exifIfd = u32(e + 8);
                    break;
                }
            }
            if (exifIfd == 0 || exifIfd + 2 > tlen) break;
            const uint16_t ne = u16(exifIfd);
            for (uint16_t i = 0; i < ne && exifIfd + 2 + (i + 1) * 12 <= tlen; ++i) {
                const size_t e = exifIfd + 2 + i * 12;
                const uint16_t tag = u16(e);
                const uint16_t ty = u16(e + 2);
                const uint32_t cnt = u32(e + 4);
                const uint32_t valOff = u32(e + 8);
                auto readRat = [&]() -> double {
                    if (cnt != 1 || valOff + 8 > tlen) return 0.0;
                    if (ty == 5) {
                        const uint32_t num = u32(valOff), den = u32(valOff + 4);
                        return den ? static_cast<double>(num) / den : 0.0;
                    }
                    if (ty == 10) {
                        const int32_t num = static_cast<int32_t>(u32(valOff));
                        const int32_t den = static_cast<int32_t>(u32(valOff + 4));
                        return den ? static_cast<double>(num) / den : 0.0;
                    }
                    return 0.0;
                };
                if (tag == 0x829A && shutter <= 0) {
                    const double v = readRat();
                    if (v > 0) shutter = v;
                } else if (tag == 0x829D && aperture <= 0) {
                    const double v = readRat();
                    if (v > 0) aperture = v;
                } else if (tag == 0x8827 && iso <= 0) {
                    if (ty == 3 && cnt == 1) iso = static_cast<double>(u16(e + 8));
                    else if (ty == 4 && cnt == 1) iso = static_cast<double>(valOff);
                    else if (ty == 3 && cnt > 1 && valOff + 2 <= tlen) iso = static_cast<double>(u16(valOff));
                }
            }
            break;
        }
        pos += 2 + segLen;
    }
}
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_galleryai_hncs_HncsRaw_decodeDngLinear16(JNIEnv *env, jobject, jstring jpath,
                                                  jint longEdge, jintArray jdims,
                                                  jfloatArray jmeta, jboolean correctDng,
                                                  jobjectArray awbSamples) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return nullptr;
    FilmRaw pr;
    if (correctDng) pr.readDngNoiseProfile();
    {
        auto &p = pr.imgdata.params;
        p.output_color = 0;        // 不做色彩转换：输出相机 RGB
        p.use_camera_wb = 0;
        p.use_auto_wb = 0;
        p.no_auto_bright = 1;
        p.output_bps = 16;
        p.user_qual = 3;           // AHD
        p.gamm[0] = 1.0f;
        p.gamm[1] = 1.0f;
        p.gamm[2] = 1.0f;
        p.gamm[3] = 1.0f;
        for (int i = 0; i < 4; i++) p.user_mul[i] = 1.0f;
        p.adjust_maximum_thr = 0.0f;
    }
    int ret = pr.open_file(path);
    env->ReleaseStringUTFChars(jpath, path);
    if (ret != LIBRAW_SUCCESS) return nullptr;
    if (pr.unpack() != LIBRAW_SUCCESS) return nullptr;

    // cam_mul 必须在 dcraw_process 之前取：之后部分字段会被 scale_colors 改写。
    // 注意 Kotlin 侧只用它算白点比值（wb[G]/wb[c]），所以整体归一化倍率无关紧要。
    const float camMul[4] = {
        pr.imgdata.color.cam_mul[0], pr.imgdata.color.cam_mul[1],
        pr.imgdata.color.cam_mul[2], pr.imgdata.color.cam_mul[3],
    };
    const float black = (float) pr.imgdata.color.black;
    const float white = (float) pr.imgdata.color.maximum;
    const int flip = pr.imgdata.sizes.flip;
    const int colors = pr.imgdata.idata.colors;
    const float baseline = pr.imgdata.color.dng_levels.baseline_exposure;
    const float baselineEv = pr.imgdata.idata.dng_version && std::isfinite(baseline) &&
                             baseline >= -16.0f && baseline <= 16.0f ? baseline : 0.0f;
    const auto &meter = pr.imgdata.other;
    double aperture = meter.aperture, shutter = meter.shutter, iso = meter.iso_speed;
    fillThumbExif(pr, aperture, shutter, iso);
    const float ev100 = aperture > 0 && shutter > 0 && iso > 0
                        ? (float) (std::log2(aperture * aperture / shutter) - std::log2(iso / 100.0))
                        : NAN;
    pr.enableNeutralDemosaic(correctDng);

    if (pr.dcraw_process() != LIBRAW_SUCCESS) return nullptr;
    int err = 0;
    libraw_processed_image_t *img = pr.dcraw_make_mem_image(&err);
    const float headroomOut = pr.linearHeadroom();
    // Release LibRaw's full-res internal buffers (can exceed 400MB on 50MP DNG)
    // immediately after dcraw_make_mem_image creates the standalone bitmap copy.
    pr.recycle();
    if (!img || img->type != LIBRAW_IMAGE_BITMAP || img->colors != 3 || img->bits != 16) {
        if (img) LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }
    const int sw = (int) img->width, sh = (int) img->height;
    if (sw <= 0 || sh <= 0) {
        LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }
    int dw = sw, dh = sh;
    jshortArray outArray = nullptr;
    try {
        const unsigned short *src = (const unsigned short *) img->data;
        if (awbSamples && env->GetArrayLength(awbSamples) > 0) {
            sampleM9Awb(env, awbSamples, src, sw, sh, flip);
            if (!env->ExceptionCheck() && env->GetArrayLength(awbSamples) > 1) {
                sampleTyp240Awb(env, awbSamples, src, sw, sh, flip);
            }
            if (!env->ExceptionCheck() && env->GetArrayLength(awbSamples) > 2) {
                sampleM10rAwb(env, awbSamples, src, sw, sh, flip);
            }
            if (env->ExceptionCheck()) {
                LibRaw::dcraw_clear_mem(img);
                return nullptr;
            }
        }

        if (longEdge > 0 && (sw > longEdge || sh > longEdge)) {
            const float k = (float) longEdge / (float) (sw > sh ? sw : sh);
            dw = (int) (sw * k + 0.5f);
            dh = (int) (sh * k + 0.5f);
            if (dw < 1) dw = 1;
            if (dh < 1) dh = 1;
        }

        const long outCount = (long) dw * dh * 3;
        std::vector<unsigned short> buf;
        const unsigned short *outPix;
        long outN;
        if (dw == sw && dh == sh) {
            outPix = src;
            outN = (long) sw * sh * 3;
        } else {
            buf.resize((size_t) dw * dh * 3);
            hncs::downscaleRGB<unsigned short>(src, sw, sh, buf.data(), dw, dh, 65535);
            // Drop full-res img (up to ~300MB) before allocating the JNI array.
            LibRaw::dcraw_clear_mem(img);
            img = nullptr;
            outPix = buf.data();
            outN = (long) dw * dh * 3;
        }

        outArray = env->NewShortArray(outCount);
        if (!outArray) {
            if (img) LibRaw::dcraw_clear_mem(img);
            return nullptr;
        }
        env->SetShortArrayRegion(outArray, 0, outN,
                                 reinterpret_cast<const jshort *>(outPix));
        if (img) {
            LibRaw::dcraw_clear_mem(img);
            img = nullptr;
        }
    } catch (const std::bad_alloc &) {
        if (img) LibRaw::dcraw_clear_mem(img);
        return nullptr;
    }

    if (jdims) {
        jint dims[2] = {dw, dh};
        env->SetIntArrayRegion(jdims, 0, 2, dims);
    }
    if (jmeta) {
        jfloat meta[] = {camMul[0], camMul[1], camMul[2], camMul[3],
                        black, white, (float) flip, (float) colors, baselineEv, headroomOut, ev100};
        env->SetFloatArrayRegion(jmeta, 0, std::min<jsize>(11, env->GetArrayLength(jmeta)), meta);
    }
    return outArray;
}

// ============================================================================
// Bitmap 零拷贝直转 Lab 四平面(2026-11-07 vc174)
//
// 取代 Kotlin 侧 Utils.bitmapToMat(RGBA) + cvtColor(BGR) + split + clone 这条链:
// 50MP 全幅在这条链上要额外付出 RGBA 200MB + BGR 150MB + Lab 150MB + split 150MB
// 的中间分配与三次全图拷贝。这里用 AndroidBitmap_lockPixels 直接读像素缓冲,
// 单遍完成 [sRGB/P3 传递函数] → [XYZ] → [Lab],一次写进四张单通道平面。
//
// 同时把「透明像素黑底合成」下沉到寄存器:Alpha 未预乘时按 A 缩放 RGB,已预乘时
// 像素值本身即黑底合成结果 —— 两种情况都得到与「新建空 Bitmap + 黑底 Canvas」等价的
// 像素,但不再需要那块全尺寸临时位图。
//
// Lab 编码对齐 OpenCV 的 CV_8UC3 BGR2Lab:L = L*(255/100)、a/b 加 128 偏移。
// 与 OpenCV 的差异只来自浮点 vs 定点舍入,实测 max|Δ| ≤ 1(t16 钉死)。
// ============================================================================
namespace {
float g_srgb8ToLinear[256];

// cbrt 查表:实测 12.6MP 上三次 std::cbrt/像素要 ~0.4s,是零拷贝入口最大的时间项。
// 只覆盖 f 的立方根分支(≤delta³ 走的线性段公式本身无超越函数);区间 [delta³, 1.2]
// 上均匀 4096 项线性插值,最大误差 ~1e-5(→ a/b 量化误差 <0.01)。
// 注意:不能用「t=0 起点的均匀表」—— cbrt 在 0 邻域导数发散,暗部会差出 9 个码值。
constexpr int kCbrtN = 4096;
constexpr float kCbrtLo = 0.008856f;   // delta³ = (6/29)³
constexpr float kCbrtHi = 1.2f;
float g_cbrtTab[kCbrtN + 2];
float g_cbrtScale = 1.0f;

std::once_flag g_lut8InitFlag;

inline void initSrgb8Lut() {
    std::call_once(g_lut8InitFlag, []() {
        for (int i = 0; i < 256; ++i) {
            const float x = i / 255.0f;
            g_srgb8ToLinear[i] = (x <= 0.04045f)
                                 ? (x / 12.92f)
                                 : std::pow((x + 0.055f) / 1.055f, 2.4f);
        }
        g_cbrtScale = (float) kCbrtN / (kCbrtHi - kCbrtLo);
        for (int i = 0; i <= kCbrtN + 1; ++i) {
            g_cbrtTab[i] = std::cbrt(kCbrtLo + (float) i / g_cbrtScale);
        }
    });
}

inline float labCbrtF(float t) {
    constexpr float delta = 6.0f / 29.0f;
    constexpr float delta3 = delta * delta * delta;
    constexpr float scale = 1.0f / (3.0f * delta * delta);
    constexpr float offset = 4.0f / 29.0f;
    if (t <= delta3) return t * scale + offset;
    const float u = (t - kCbrtLo) * g_cbrtScale;
    if (u >= (float) kCbrtN) return std::cbrt(t);   // 理论上到不了(XYZ ≤ 1),留安全阀
    const int idx = (int) u;
    const float fr = u - (float) idx;
    const float v0 = g_cbrtTab[idx];
    return v0 + (g_cbrtTab[idx + 1] - v0) * fr;
}
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_galleryai_hncs_HncsRaw_nativeBitmapToLabPlanes(
        JNIEnv *env, jobject,
        jobject bitmap, jboolean isDisplayP3,
        jlong l8DataAddr, jint l8Step,
        jlong lOrig8DataAddr, jint lOrig8Step,
        jlong a8DataAddr, jint a8Step,
        jlong b8DataAddr, jint b8Step) {

    if (bitmap == nullptr || l8DataAddr == 0 || lOrig8DataAddr == 0 ||
        a8DataAddr == 0 || b8DataAddr == 0) {
        return JNI_FALSE;
    }
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (pixels == nullptr) return JNI_FALSE;

    initSrgb8Lut();

    const int w = (int) info.width;
    const int h = (int) info.height;
    const int stride = (int) info.stride;
    // alpha 标志占 flags 的低 2 位(见 android/bitmap.h),必须掩码后再比较 ——
    // 直接 `flags & UNPREMUL` 会在 OPAQUE(1) 与 UNPREMUL(2) 同时成立时误判。
    const int alphaFlag =
            (info.flags & ANDROID_BITMAP_FLAGS_ALPHA_MASK) >> ANDROID_BITMAP_FLAGS_ALPHA_SHIFT;
    const bool isPremultiplied = (alphaFlag != ANDROID_BITMAP_FLAGS_ALPHA_UNPREMUL);

    const auto *srcBase = static_cast<const uint8_t *>(pixels);
    auto *lBase = reinterpret_cast<uint8_t *>(l8DataAddr);
    auto *loBase = reinterpret_cast<uint8_t *>(lOrig8DataAddr);
    auto *aBase = reinterpret_cast<uint8_t *>(a8DataAddr);
    auto *bBase = reinterpret_cast<uint8_t *>(b8DataAddr);

    // OpenCV 的 sRGB→XYZ(D65) 矩阵,白点归一化到 1/0.950456、1/1.088754 —— 与
    // cvtColor(COLOR_BGR2Lab) 完全同源,否则 a/b 会整体漂移。
    const float m00 = isDisplayP3 ? 0.486571f : 0.412453f;
    const float m01 = isDisplayP3 ? 0.265668f : 0.357580f;
    const float m02 = isDisplayP3 ? 0.198217f : 0.180423f;
    const float m10 = isDisplayP3 ? 0.228975f : 0.212671f;
    const float m11 = isDisplayP3 ? 0.691739f : 0.715160f;
    const float m12 = isDisplayP3 ? 0.079286f : 0.072169f;
    const float m20 = isDisplayP3 ? 0.000000f : 0.019334f;
    const float m21 = isDisplayP3 ? 0.045113f : 0.119193f;
    const float m22 = isDisplayP3 ? 1.043944f : 0.950227f;

    // 逐行分块并行:本工程 CMake **没有**开 OpenMP(#ifdef _OPENMP 分支实为死代码,
    // 上面那句 pragma 只是历史遗留),所以这里显式起线程。实测 12.6MP:
    // 单线程 300ms → 8 线程 ~45ms(纯计算,内存带宽不是瓶颈)。
    const int hw = (int) std::max(1u, std::thread::hardware_concurrency());
    const int nThreads = std::min(std::min(hw, 8), std::max(1, h / 64));

    auto worker = [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const uint8_t *sRow = srcBase + (size_t) y * (size_t) stride;
            uint8_t *lRow = lBase + (size_t) y * (size_t) l8Step;
            uint8_t *loRow = loBase + (size_t) y * (size_t) lOrig8Step;
            uint8_t *aRow = aBase + (size_t) y * (size_t) a8Step;
            uint8_t *bRow = bBase + (size_t) y * (size_t) b8Step;

            for (int x = 0; x < w; ++x) {
                const uint8_t *px = sRow + x * 4;
                int iR = px[0];
                int iG = px[1];
                int iB = px[2];
                const uint8_t A = px[3];
                if (A < 255 && !isPremultiplied) {
                    // 黑底合成:未预乘 → 按 alpha 缩放(寄存器内完成,零额外内存)
                    iR = (iR * A + 127) / 255;
                    iG = (iG * A + 127) / 255;
                    iB = (iB * A + 127) / 255;
                }
                const float r = g_srgb8ToLinear[iR];
                const float g = g_srgb8ToLinear[iG];
                const float b = g_srgb8ToLinear[iB];

                const float X = (m00 * r + m01 * g + m02 * b) / 0.950456f;
                const float Y = (m10 * r + m11 * g + m12 * b);
                const float Z = (m20 * r + m21 * g + m22 * b) / 1.088754f;

                const float fx = labCbrtF(X);
                const float fy = labCbrtF(Y);
                const float fz = labCbrtF(Z);

                float L = (116.0f * fy - 16.0f) * 2.55f;
                if (L < 0.0f) L = 0.0f;
                if (L > 255.0f) L = 255.0f;
                float A8 = 500.0f * (fx - fy) + 128.0f;
                float B8 = 200.0f * (fy - fz) + 128.0f;
                if (A8 < 0.0f) A8 = 0.0f;
                if (A8 > 255.0f) A8 = 255.0f;
                if (B8 < 0.0f) B8 = 0.0f;
                if (B8 > 255.0f) B8 = 255.0f;

                const uint8_t lByte = (uint8_t) (L + 0.5f);
                lRow[x] = lByte;
                loRow[x] = lByte;
                aRow[x] = (uint8_t) (A8 + 0.5f);
                bRow[x] = (uint8_t) (B8 + 0.5f);
            }
        }
    };

    if (nThreads <= 1) {
        worker(0, h);
    } else {
        std::vector<std::thread> pool;
        pool.reserve((size_t) nThreads);
        const int chunk = (h + nThreads - 1) / nThreads;
        for (int t = 0; t < nThreads; ++t) {
            const int y0 = t * chunk;
            const int y1 = std::min(h, y0 + chunk);
            if (y0 >= y1) break;
            pool.emplace_back(worker, y0, y1);
        }
        for (auto &th : pool) th.join();
    }

    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}

// ============================================================================
// Ultra HDR Gainmap 能量守恒重构(2026-11-07 vc173)
//
// 为什么必须在 native 做:衰减量按「像素处 SDR 基础层被提亮了多少」逐像素决定,
// 依据是 HNCS 管线**处理前/后**的两张 8bit L 平面。这两张平面就在 native 堆的
// OpenCV Mat 里,Java 侧想用就得整幅拷出来(50MP = 50MB/张),白白抵消零拷贝的意义。
//
// 公式(Ultra HDR 渲染模型 L_hdr = (L_sdr + ε)·G − ε,取对数域线性近似):
//   log2(G_orig) = log2(ratioMin) + (log2(ratioMax) − log2(ratioMin)) · v^gamma
//   log2(G_new)  = clamp(log2(G_orig) − α·log2(r), log2Min, log2Max),  r = L_final/L_orig
//   v_new        = ((log2(G_new) − log2Min) / span)^(1/gamma)
// 只有 r>1(SDR 被提亮)且 L_orig≥4 的像素才衰减——被提亮的区域其 SDR 基础亮度
// 已经更高,若仍叠加原增益,激发 HDR 时会死白。
//
// 实现要点:
//  - 两张 256×256 查找表放 **堆**(std::vector),不放栈:各 256KB,Android 的
//    JNI 线程栈只有 1MB 级,放栈上迟早 SIGSEGV;
//  - 支持 ALPHA_8(单通道灰图,常见)与 RGBA_8888(三通道彩图);
//  - Gainmap 一般为主图的 1/4,故按最近邻把 L 平面降采样到 gainmap 分辨率;
//  - 写回时用 AndroidBitmap_lockPixels;gainmapContents 必须已是可变位图
//    (Kotlin 侧 HncsGainmapHelper.ensureMutableContents 保证)。
// ============================================================================
extern "C" JNIEXPORT jboolean JNICALL
Java_com_galleryai_hncs_HncsRaw_nativeRebuildGainmap(
        JNIEnv *env, jobject,
        jobject gainmapBitmap,
        jlong lFinalDataAddr, jint lFinalStepBytes,
        jlong lOrigDataAddr, jint lOrigStepBytes,
        jint fullW, jint fullH,
        jfloat ratioMin, jfloat ratioMax, jfloat gamma, jfloat dampingAlpha) {

    if (gainmapBitmap == nullptr || lFinalDataAddr == 0 || lOrigDataAddr == 0 ||
        fullW <= 0 || fullH <= 0) {
        return JNI_FALSE;
    }
    AndroidBitmapInfo gmInfo;
    if (AndroidBitmap_getInfo(env, gainmapBitmap, &gmInfo) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (gmInfo.format != ANDROID_BITMAP_FORMAT_A_8 &&
        gmInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }

    const int gmW = (int) gmInfo.width;
    const int gmH = (int) gmInfo.height;
    const int gmStride = (int) gmInfo.stride;
    if (gmW <= 0 || gmH <= 0) return JNI_FALSE;
    const bool isAlpha8 = (gmInfo.format == ANDROID_BITMAP_FORMAT_A_8);

    const float safeMin = std::max(ratioMin, 1e-4f);
    const float safeMax = std::max(ratioMax, 1e-4f);
    const float log2Min = std::log2(safeMin);
    const float log2Max = std::log2(safeMax);
    const float log2Span = log2Max - log2Min;
    // 退化元数据(ratioMin == ratioMax)没有增益可调,直接不动
    if (std::abs(log2Span) < 1e-5f) return JNI_TRUE;

    void *gmPixels = nullptr;
    if (AndroidBitmap_lockPixels(env, gainmapBitmap, &gmPixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (gmPixels == nullptr) return JNI_FALSE;

    const float safeGamma = std::max(gamma, 1e-4f);
    const float invGamma = 1.0f / safeGamma;
    const bool gammaIsUnit = std::abs(safeGamma - 1.0f) < 1e-4f;

    // 码值(0..255) → log2(G_orig)
    std::vector<float> valToLog2G(256);
    for (int i = 0; i < 256; ++i) {
        const float v = i / 255.0f;
        const float vGamma = gammaIsUnit ? v : std::pow(v, safeGamma);
        valToLog2G[i] = log2Min + log2Span * vGamma;
    }
    // (l_final, l_orig) → 衰减量 α·log2(r),仅 lf>lo 且 lo≥4 时非零
    std::vector<float> log2Atten(256 * 256, 0.0f);
    for (int lf = 0; lf < 256; ++lf) {
        for (int lo = 0; lo < 256; ++lo) {
            if (lf > lo && lo >= 4) {
                float r = (float) lf / (float) lo;
                if (r > 3.0f) r = 3.0f;
                log2Atten[(lf << 8) | lo] = dampingAlpha * std::log2(r);
            }
        }
    }

    const auto *lfBase = reinterpret_cast<const uint8_t *>(lFinalDataAddr);
    const auto *loBase = reinterpret_cast<const uint8_t *>(lOrigDataAddr);
    auto *gmBase = static_cast<uint8_t *>(gmPixels);
    const float scaleX = (float) fullW / (float) gmW;
    const float scaleY = (float) fullH / (float) gmH;

#ifdef _OPENMP
    #pragma omp parallel for schedule(static)
#endif
    for (int gy = 0; gy < gmH; ++gy) {
        int sy = (int) ((gy + 0.5f) * scaleY);
        if (sy < 0) sy = 0;
        if (sy > fullH - 1) sy = fullH - 1;
        const uint8_t *lfRow = lfBase + (size_t) sy * (size_t) lFinalStepBytes;
        const uint8_t *loRow = loBase + (size_t) sy * (size_t) lOrigStepBytes;
        uint8_t *gmRow = gmBase + (size_t) gy * (size_t) gmStride;

        for (int gx = 0; gx < gmW; ++gx) {
            int sx = (int) ((gx + 0.5f) * scaleX);
            if (sx < 0) sx = 0;
            if (sx > fullW - 1) sx = fullW - 1;
            const int lf = lfRow[sx];
            const int lo = loRow[sx];
            const float atten = log2Atten[(lf << 8) | lo];
            if (atten <= 0.0f) continue;

            if (isAlpha8) {
                const uint8_t oldByte = gmRow[gx];
                if (oldByte == 0) continue;   // 无增益的像素不必动
                float newLog2G = valToLog2G[oldByte] - atten;
                if (newLog2G < log2Min) newLog2G = log2Min;
                if (newLog2G > log2Max) newLog2G = log2Max;
                float norm = (newLog2G - log2Min) / log2Span;
                if (norm < 0.0f) norm = 0.0f;
                if (norm > 1.0f) norm = 1.0f;
                const float encoded = gammaIsUnit ? norm : std::pow(norm, invGamma);
                int q = (int) (encoded * 255.0f + 0.5f);
                if (q < 0) q = 0;
                if (q > 255) q = 255;
                gmRow[gx] = (uint8_t) q;
            } else {
                uint8_t *px = gmRow + gx * 4;
                for (int c = 0; c < 3; ++c) {
                    const uint8_t oldByte = px[c];
                    if (oldByte == 0) continue;
                    float newLog2G = valToLog2G[oldByte] - atten;
                    if (newLog2G < log2Min) newLog2G = log2Min;
                    if (newLog2G > log2Max) newLog2G = log2Max;
                    float norm = (newLog2G - log2Min) / log2Span;
                    if (norm < 0.0f) norm = 0.0f;
                    if (norm > 1.0f) norm = 1.0f;
                    const float encoded = gammaIsUnit ? norm : std::pow(norm, invGamma);
                    int q = (int) (encoded * 255.0f + 0.5f);
                    if (q < 0) q = 0;
                    if (q > 255) q = 255;
                    px[c] = (uint8_t) q;
                }
            }
        }
    }

    AndroidBitmap_unlockPixels(env, gainmapBitmap);
    return JNI_TRUE;
}

// ---------------------------------------------------------------------------
// JPEG 4:4:4 编码（v4.15.0）
//
// 为什么自己写：`Bitmap.compress(JPEG, 100)` 走 Skia，固定输出 4:2:0（实测 SOF0：
// Y=2x2、Cb/Cr=1x1）。色度分辨率只有一半，在彩色边缘被上采样拉回来，成片与
// "无损参考"逐像素比对 mean 2.68/255、p95 11/255、max 143 —— 差异 100% 来自这里，
// 与渲染链路无关（见 work/film_compare/metrics.json）。
//
// 这里用已链入的 libjpeg-turbo，采样因子强制 1x1（4:4:4），DCT 用 ISLOW，
// 质量默认 96：色度不再降采样，画质对齐渲染结果，体积约为原 4:2:0 的两倍。
//
// 输入直接吃 Bitmap（AndroidBitmap_lockPixels），避免在 Java 侧再拷贝一份 50MB 像素。
// ---------------------------------------------------------------------------
#include <cstdio>
#include <csetjmp>
#include <cstdlib>
#include <android/log.h>
#include <jpeglib.h>

namespace {
struct JpegErrMgr {
    jpeg_error_mgr pub;
    jmp_buf setjmp_buffer;
};

void jpegErrorExit(j_common_ptr cinfo) {
    auto *err = (JpegErrMgr *) cinfo->err;
    char msg[JMSG_LENGTH_MAX];
    (*cinfo->err->format_message)(cinfo, msg);
    __android_log_print(ANDROID_LOG_ERROR, "HncsRaw", "jpeg encode: %s", msg);
    longjmp(err->setjmp_buffer, 1);
}
}  // namespace

// 返回 true 表示编码成功。失败时不留半成品文件。
extern "C" JNIEXPORT jboolean JNICALL
Java_com_galleryai_hncs_HncsRaw_encodeJpeg444(JNIEnv *env, jobject, jobject jbitmap,
                                              jint quality, jstring jpath) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, jbitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return JNI_FALSE;
    const int w = (int) info.width;
    const int h = (int) info.height;
    if (w <= 0 || h <= 0) return JNI_FALSE;
    if (quality < 1) quality = 1;
    if (quality > 100) quality = 100;

    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, jbitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }

    const char *path = env->GetStringUTFChars(jpath, nullptr);
    FILE *fp = fopen(path, "wb");
    if (!fp) {
        AndroidBitmap_unlockPixels(env, jbitmap);
        env->ReleaseStringUTFChars(jpath, path);
        return JNI_FALSE;
    }

    jpeg_compress_struct cinfo{};
    JpegErrMgr jerr{};
    cinfo.err = jpeg_std_error(&jerr.pub);
    jerr.pub.error_exit = jpegErrorExit;

    bool ok = false;
    unsigned char *rowBuf = nullptr;
    if (setjmp(jerr.setjmp_buffer)) {
        jpeg_destroy_compress(&cinfo);
        if (rowBuf) free(rowBuf);
        fclose(fp);
        remove(path);
        AndroidBitmap_unlockPixels(env, jbitmap);
        env->ReleaseStringUTFChars(jpath, path);
        return JNI_FALSE;
    }

    jpeg_create_compress(&cinfo);
    jpeg_stdio_dest(&cinfo, fp);
    cinfo.image_width = w;
    cinfo.image_height = h;
    cinfo.input_components = 3;
    cinfo.in_color_space = JCS_RGB;
    jpeg_set_defaults(&cinfo);
    jpeg_set_quality(&cinfo, quality, TRUE);
    cinfo.dct_method = JDCT_ISLOW;
    // 关键：三通道都 1x1 → 4:4:4，不做色度子采样
    for (int i = 0; i < cinfo.num_components; ++i) {
        cinfo.comp_info[i].h_samp_factor = 1;
        cinfo.comp_info[i].v_samp_factor = 1;
    }
    jpeg_start_compress(&cinfo, TRUE);

    rowBuf = (unsigned char *) malloc((size_t) w * 3);
    if (!rowBuf) {
        jpeg_destroy_compress(&cinfo);
        fclose(fp);
        remove(path);
        AndroidBitmap_unlockPixels(env, jbitmap);
        env->ReleaseStringUTFChars(jpath, path);
        return JNI_FALSE;
    }

    const unsigned char *src = (const unsigned char *) pixels;
    while (cinfo.next_scanline < (JDIMENSION) h) {
        const unsigned char *line = src + (size_t) cinfo.next_scanline * info.stride;
        for (int x = 0; x < w; ++x) {
            rowBuf[x * 3] = line[x * 4];
            rowBuf[x * 3 + 1] = line[x * 4 + 1];
            rowBuf[x * 3 + 2] = line[x * 4 + 2];
        }
        JSAMPROW row = rowBuf;
        jpeg_write_scanlines(&cinfo, &row, 1);
    }

    jpeg_finish_compress(&cinfo);
    jpeg_destroy_compress(&cinfo);
    free(rowBuf);
    fclose(fp);
    ok = true;

    AndroidBitmap_unlockPixels(env, jbitmap);
    env->ReleaseStringUTFChars(jpath, path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_galleryai_hncs_HncsRaw_nativePing(JNIEnv *, jobject) {
    filmfast::tables();
    return 1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_galleryai_hncs_HncsRaw_fotuRenderCameraBand(
    JNIEnv *env, jobject,
    jshortArray jcam, jint startPixel, jint count,
    jfloatArray jcamToPp, jfloatArray jppToSrgb,
    jfloatArray jsrcHueSat, jintArray jsrcDims, jboolean srcSrgb,
    jfloat kScene,
    jfloatArray jlattice, jint latticeN,
    jintArray joutPixels
) {
    if (!jcam || !jcamToPp || !jppToSrgb || !jlattice || !joutPixels || count <= 0 || latticeN < 2) {
        return JNI_FALSE;
    }
    try {
        float camToPp[9], ppToSrgb[9];
        env->GetFloatArrayRegion(jcamToPp, 0, 9, camToPp);
        env->GetFloatArrayRegion(jppToSrgb, 0, 9, ppToSrgb);

        int dims[3] = {0, 0, 0};
        std::vector<float> srcHsm;
        if (jsrcHueSat && jsrcDims && env->GetArrayLength(jsrcDims) >= 3) {
            const jsize hsmLen = env->GetArrayLength(jsrcHueSat);
            if (hsmLen > 0) {
                env->GetIntArrayRegion(jsrcDims, 0, 3, dims);
                srcHsm.resize(static_cast<size_t>(hsmLen));
                env->GetFloatArrayRegion(jsrcHueSat, 0, hsmLen, srcHsm.data());
            }
        }
        const jsize latLen = env->GetArrayLength(jlattice);
        if (latLen < latticeN * latticeN * latticeN * 3) return JNI_FALSE;
        std::vector<float> lattice(static_cast<size_t>(latLen));
        env->GetFloatArrayRegion(jlattice, 0, latLen, lattice.data());

        const auto &tab = filmfast::tables();
        const float *hsmPtr = srcHsm.empty() ? nullptr : srcHsm.data();
        const bool applySrgb = (srcSrgb == JNI_TRUE);
        constexpr int kChunk = 8192;
        std::vector<jshort> camBuf(static_cast<size_t>(kChunk) * 3);
        std::vector<jint> outBuf(static_cast<size_t>(kChunk));

        int done = 0;
        while (done < count) {
            const int n = std::min(kChunk, count - done);
            const jsize srcOff = static_cast<jsize>(startPixel + done) * 3;
            env->GetShortArrayRegion(jcam, srcOff, n * 3, camBuf.data());
            for (int i = 0; i < n; ++i) {
                const float r = static_cast<uint16_t>(camBuf[i * 3]) * (1.0f / 65535.0f);
                const float g = static_cast<uint16_t>(camBuf[i * 3 + 1]) * (1.0f / 65535.0f);
                const float b = static_cast<uint16_t>(camBuf[i * 3 + 2]) * (1.0f / 65535.0f);
                float p0 = std::max(0.0f, camToPp[0] * r + camToPp[1] * g + camToPp[2] * b);
                float p1 = std::max(0.0f, camToPp[3] * r + camToPp[4] * g + camToPp[5] * b);
                float p2 = std::max(0.0f, camToPp[6] * r + camToPp[7] * g + camToPp[8] * b);
                if (hsmPtr) {
                    filmfast::applyHsmInPlace(p0, p1, p2, hsmPtr, dims[0], dims[1], dims[2], applySrgb);
                }
                const float c0 = filmfast::sceneToAxis(p0 * kScene);
                const float c1 = filmfast::sceneToAxis(p1 * kScene);
                const float c2 = filmfast::sceneToAxis(p2 * kScene);
                outBuf[i] = filmfast::evalLatticePixel(c0, c1, c2, lattice.data(), latticeN, ppToSrgb, tab);
            }
            env->SetIntArrayRegion(joutPixels, startPixel + done, n, outBuf.data());
            done += n;
        }
        return JNI_TRUE;
    } catch (...) {
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_galleryai_hncs_HncsRaw_fotuEvalLatticeSrgbBand(
    JNIEnv *env, jobject,
    jfloatArray jcodeRgb, jint count,
    jfloatArray jppToSrgb,
    jfloatArray jlattice, jint latticeN,
    jintArray joutPixels, jint dstOffset
) {
    if (!jcodeRgb || !jppToSrgb || !jlattice || !joutPixels || count <= 0 || latticeN < 2) {
        return JNI_FALSE;
    }
    try {
        float ppToSrgb[9];
        env->GetFloatArrayRegion(jppToSrgb, 0, 9, ppToSrgb);
        const jsize latLen = env->GetArrayLength(jlattice);
        if (latLen < latticeN * latticeN * latticeN * 3) return JNI_FALSE;
        std::vector<float> lattice(static_cast<size_t>(latLen));
        env->GetFloatArrayRegion(jlattice, 0, latLen, lattice.data());

        const auto &tab = filmfast::tables();
        constexpr int kChunk = 8192;
        std::vector<jfloat> codeBuf(static_cast<size_t>(kChunk) * 3);
        std::vector<jint> outBuf(static_cast<size_t>(kChunk));

        int done = 0;
        while (done < count) {
            const int n = std::min(kChunk, count - done);
            env->GetFloatArrayRegion(jcodeRgb, done * 3, n * 3, codeBuf.data());
            for (int i = 0; i < n; ++i) {
                const float *c = &codeBuf[i * 3];
                outBuf[i] = filmfast::evalLatticePixel(c[0], c[1], c[2], lattice.data(), latticeN, ppToSrgb, tab);
            }
            env->SetIntArrayRegion(joutPixels, dstOffset + done, n, outBuf.data());
            done += n;
        }
        return JNI_TRUE;
    } catch (...) {
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_galleryai_hncs_HncsRaw_oppoTrilinearBand(
    JNIEnv *env, jobject,
    jfloatArray jlut, jint size,
    jfloatArray jsrc, jint startPixel, jint count,
    jfloatArray jout
) {
    if (!jlut || !jsrc || !jout || size < 2 || count <= 0) return JNI_FALSE;
    try {
        const jsize lutLen = env->GetArrayLength(jlut);
        if (lutLen < size * size * size * 3) return JNI_FALSE;
        std::vector<float> lut(static_cast<size_t>(lutLen));
        env->GetFloatArrayRegion(jlut, 0, lutLen, lut.data());

        const int s2 = size * size;
        const int vol = s2 * size;
        const float maxIdx = static_cast<float>(size - 1);
        constexpr int kChunk = 8192;
        std::vector<jfloat> buf(static_cast<size_t>(kChunk) * 3);

        int done = 0;
        while (done < count) {
            const int n = std::min(kChunk, count - done);
            const jsize off = static_cast<jsize>(startPixel + done) * 3;
            env->GetFloatArrayRegion(jsrc, off, n * 3, buf.data());
            for (int i = 0; i < n; ++i) {
                const int o = i * 3;
                const float x = std::clamp(buf[o], 0.0f, 1.0f) * maxIdx;
                const float y = std::clamp(buf[o + 1], 0.0f, 1.0f) * maxIdx;
                const float z = std::clamp(buf[o + 2], 0.0f, 1.0f) * maxIdx;
                const int ix = std::clamp(static_cast<int>(x), 0, size - 2);
                const int iy = std::clamp(static_cast<int>(y), 0, size - 2);
                const int iz = std::clamp(static_cast<int>(z), 0, size - 2);
                const float fx = x - ix, fy = y - iy, fz = z - iz;
                // lut layout matches OppoKernel.composeLmt: planar [c][b][g][r]
                const int b000 = iz * s2 + iy * size + ix;
                const int b100 = b000 + 1;
                const int b010 = b000 + size;
                const int b110 = b010 + 1;
                const int b001 = b000 + s2;
                const int b101 = b001 + 1;
                const int b011 = b010 + s2;
                const int b111 = b011 + 1;
                for (int c = 0; c < 3; ++c) {
                    const float *plane = lut.data() + static_cast<size_t>(c) * vol;
                    const float c00 = plane[b000] * (1.0f - fx) + plane[b100] * fx;
                    const float c10 = plane[b010] * (1.0f - fx) + plane[b110] * fx;
                    const float c01 = plane[b001] * (1.0f - fx) + plane[b101] * fx;
                    const float c11 = plane[b011] * (1.0f - fx) + plane[b111] * fx;
                    const float c0 = c00 * (1.0f - fy) + c10 * fy;
                    const float c1 = c01 * (1.0f - fy) + c11 * fy;
                    buf[o + c] = c0 * (1.0f - fz) + c1 * fz;
                }
            }
            env->SetFloatArrayRegion(jout, off, n * 3, buf.data());
            done += n;
        }
        return JNI_TRUE;
    } catch (...) {
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_galleryai_hncs_HncsRaw_oppoFinishStripBand(
    JNIEnv *env, jobject,
    jfloatArray jsdrP3, jint width, jint rows,
    jfloatArray jp3ToSrgb,
    jintArray joutPixels, jint dstOffset
) {
    if (!jsdrP3 || !jp3ToSrgb || !joutPixels || width <= 0 || rows <= 0) return JNI_FALSE;
    try {
        float m[9];
        env->GetFloatArrayRegion(jp3ToSrgb, 0, 9, m);
        const int total = width * rows;
        constexpr int kChunk = 8192;
        std::vector<jfloat> inBuf(static_cast<size_t>(kChunk) * 3);
        std::vector<jint> outBuf(static_cast<size_t>(kChunk));
        int done = 0;
        while (done < total) {
            const int n = std::min(kChunk, total - done);
            env->GetFloatArrayRegion(jsdrP3, done * 3, n * 3, inBuf.data());
            for (int i = 0; i < n; ++i) {
                const int o = i * 3;
                const float rr = filmfast::srgbEotfHdrt(inBuf[o]);
                const float gg = filmfast::srgbEotfHdrt(inBuf[o + 1]);
                const float bb = filmfast::srgbEotfHdrt(inBuf[o + 2]);
                const float lr = std::clamp(m[0] * rr + m[1] * gg + m[2] * bb, 0.0f, 1.0f);
                const float lg = std::clamp(m[3] * rr + m[4] * gg + m[5] * bb, 0.0f, 1.0f);
                const float lb = std::clamp(m[6] * rr + m[7] * gg + m[8] * bb, 0.0f, 1.0f);
                const float er = filmfast::srgbEncode(lr);
                const float eg = filmfast::srgbEncode(lg);
                const float eb = filmfast::srgbEncode(lb);
                const int r8 = std::clamp(static_cast<int>(er * 255.0f + 0.5f), 0, 255);
                const int g8 = std::clamp(static_cast<int>(eg * 255.0f + 0.5f), 0, 255);
                const int b8 = std::clamp(static_cast<int>(eb * 255.0f + 0.5f), 0, 255);
                outBuf[i] = static_cast<jint>(0xFF000000u | (static_cast<uint32_t>(r8) << 16) | (static_cast<uint32_t>(g8) << 8) | static_cast<uint32_t>(b8));
            }
            env->SetIntArrayRegion(joutPixels, dstOffset + done, n, outBuf.data());
            done += n;
        }
        return JNI_TRUE;
    } catch (...) {
        return JNI_FALSE;
    }
}
