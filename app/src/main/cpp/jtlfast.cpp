#include "thirdparty/ort/onnxruntime_c_api.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <new>
#include <string>
#include <vector>

#ifdef __ARM_NEON
#include <arm_neon.h>
#endif

namespace {

thread_local std::string g_last_error;

void set_error(const char* msg) {
    g_last_error = msg ? msg : "unknown error";
}

struct OrtRuntime {
    void* handle = nullptr;
    const OrtApi* api = nullptr;
    OrtEnv* env = nullptr;
    OrtMemoryInfo* cpu_mem = nullptr;
    std::string init_error;
    ~OrtRuntime() {
        if (api) {
            if (cpu_mem) api->ReleaseMemoryInfo(cpu_mem);
            if (env) api->ReleaseEnv(env);
        }
        cpu_mem = nullptr;
        env = nullptr;
    }
};

OrtRuntime& ort_runtime() {
    static OrtRuntime rt;
    static std::once_flag once;
    std::call_once(once, []() {
        rt.handle = dlopen("libjcamortcore.so", RTLD_LAZY | RTLD_GLOBAL);
        if (!rt.handle) {
            rt.handle = dlopen("libonnxruntime.so", RTLD_LAZY | RTLD_GLOBAL);
        }
        if (!rt.handle) {
            rt.init_error = std::string("dlopen libjcamortcore.so failed: ") + (dlerror() ? dlerror() : "");
            return;
        }
        using GetApiBaseFn = const OrtApiBase*(ORT_API_CALL*)();
        auto get_base = reinterpret_cast<GetApiBaseFn>(dlsym(rt.handle, "OrtGetApiBase"));
        if (!get_base) {
            rt.init_error = "OrtGetApiBase symbol missing";
            return;
        }
        const OrtApiBase* base = get_base();
        if (!base) {
            rt.init_error = "OrtGetApiBase returned null";
            return;
        }
        rt.api = base->GetApi(ORT_API_VERSION);
        if (!rt.api) {
            rt.init_error = "OrtApi version unsupported";
            return;
        }
        OrtStatus* st = rt.api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "jtlfast", &rt.env);
        if (st) {
            rt.init_error = rt.api->GetErrorMessage(st);
            rt.api->ReleaseStatus(st);
            rt.env = nullptr;
            return;
        }
        st = rt.api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &rt.cpu_mem);
        if (st) {
            rt.init_error = rt.api->GetErrorMessage(st);
            rt.api->ReleaseStatus(st);
            rt.cpu_mem = nullptr;
        }
    });
    return rt;
}

bool check_status(const OrtApi* api, OrtStatus* st) {
    if (!st) return true;
    set_error(api->GetErrorMessage(st));
    api->ReleaseStatus(st);
    return false;
}

int env_int(const char* name, int fallback, int min_v, int max_v) {
    const char* raw = std::getenv(name);
    if (!raw || !*raw) return fallback;
    char* end = nullptr;
    long v = std::strtol(raw, &end, 10);
    if (end == raw) return fallback;
    if (v < min_v) return min_v;
    if (v > max_v) return max_v;
    return static_cast<int>(v);
}

bool env_flag(const char* name, bool fallback) {
    const char* raw = std::getenv(name);
    if (!raw || !*raw) return fallback;
    if (std::strcmp(raw, "0") == 0 || std::strcmp(raw, "false") == 0 || std::strcmp(raw, "FALSE") == 0) {
        return false;
    }
    return true;
}

struct JtlTensor {
    const char* name;
    float* data;
    int64_t shape[8];
    size_t rank;
    size_t count;
};

struct JtlSession {
    OrtSession* session = nullptr;
    bool xnnpack_active = false;
};

struct JtlRunResult {
    const OrtApi* api = nullptr;
    std::vector<OrtValue*> outputs;
    ~JtlRunResult() {
        if (!api) return;
        for (OrtValue* v : outputs) {
            if (v) api->ReleaseValue(v);
        }
    }
};

} // namespace

extern "C" {

const char* jtl_error() {
    return g_last_error.c_str();
}

void* jtl_open(const char* path) {
    if (!path || !*path) {
        set_error("empty model path");
        return nullptr;
    }
    OrtRuntime& rt = ort_runtime();
    if (!rt.api || !rt.env) {
        set_error(rt.init_error.empty() ? "ORT runtime unavailable" : rt.init_error.c_str());
        return nullptr;
    }
    const OrtApi* api = rt.api;
    const int threads = env_int("JTL_ORT_THREADS", 4, 1, 8);
    // Empirical Xiaomi 14 Ultra (Snapdragon 8 Gen 3) benchmark showed XNNPACK EP is ~2x slower
    // than ORT CPU EP on JTL's NCHW/GridSample graphs; keep CPU EP default (opt-in via env).
    const bool try_xnnpack = env_flag("JTL_ORT_XNNPACK", false);

    auto create_session = [&](bool use_xnnpack, OrtSession** out_session) -> bool {
        OrtSessionOptions* opts = nullptr;
        if (!check_status(api, api->CreateSessionOptions(&opts))) return false;
        bool ok = true;
        if (use_xnnpack) {
            char thread_buf[16];
            std::snprintf(thread_buf, sizeof(thread_buf), "%d", threads);
            const char* keys[] = {"intra_op_num_threads"};
            const char* vals[] = {thread_buf};
            // Per ORT XNNPACK docs, keep ORT intra-op pool at 1 when XNNPACK uses its own pool.
            ok = check_status(api, api->SetIntraOpNumThreads(opts, 1)) &&
                 check_status(api, api->SetInterOpNumThreads(opts, 1)) &&
                 check_status(api, api->AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0")) &&
                 check_status(api, api->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL)) &&
                 check_status(api, api->SessionOptionsAppendExecutionProvider(opts, "XNNPACK", keys, vals, 1));
        } else {
            ok = check_status(api, api->SetIntraOpNumThreads(opts, threads)) &&
                 check_status(api, api->SetInterOpNumThreads(opts, 1)) &&
                 check_status(api, api->AddSessionConfigEntry(opts, "session.intra_op.allow_spinning", "0")) &&
                 check_status(api, api->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL));
        }
        if (ok) {
            ok = check_status(api, api->CreateSession(rt.env, path, opts, out_session));
        }
        api->ReleaseSessionOptions(opts);
        return ok;
    };

    OrtSession* sess = nullptr;
    bool used_xnnpack = false;
    if (try_xnnpack) {
        if (create_session(true, &sess)) {
            used_xnnpack = true;
        } else {
            std::fprintf(stderr, "[jtlfast] XNNPACK fallback to CPU for %s: %s\n", path, g_last_error.c_str());
            sess = nullptr;
        }
    }
    if (!sess && !create_session(false, &sess)) {
        return nullptr;
    }

    auto* holder = new (std::nothrow) JtlSession();
    if (!holder) {
        api->ReleaseSession(sess);
        set_error("out of memory");
        return nullptr;
    }
    holder->session = sess;
    holder->xnnpack_active = used_xnnpack;
    return holder;
}

int jtl_session_uses_xnnpack(void* handle) {
    auto* holder = static_cast<JtlSession*>(handle);
    return (holder && holder->xnnpack_active) ? 1 : 0;
}

void jtl_close(void* handle) {
    auto* holder = static_cast<JtlSession*>(handle);
    if (!holder) return;
    OrtRuntime& rt = ort_runtime();
    if (holder->session && rt.api) {
        rt.api->ReleaseSession(holder->session);
    }
    delete holder;
}

void* jtl_run(
    void* handle,
    const JtlTensor* inputs,
    size_t n_inputs,
    const char* const* out_names,
    size_t n_outputs
) {
    auto* holder = static_cast<JtlSession*>(handle);
    if (!holder || !holder->session) {
        set_error("invalid session handle");
        return nullptr;
    }
    OrtRuntime& rt = ort_runtime();
    const OrtApi* api = rt.api;
    if (!api || !rt.cpu_mem) {
        set_error("ORT runtime unavailable");
        return nullptr;
    }

    std::vector<const char*> in_names;
    std::vector<OrtValue*> in_values;
    in_names.reserve(n_inputs);
    in_values.reserve(n_inputs);

    auto cleanup_inputs = [&]() {
        for (OrtValue* v : in_values) {
            if (v) api->ReleaseValue(v);
        }
    };

    for (size_t i = 0; i < n_inputs; ++i) {
        const JtlTensor& t = inputs[i];
        if (t.rank > 8) {
            cleanup_inputs();
            set_error("tensor rank > 8");
            return nullptr;
        }
        OrtValue* val = nullptr;
        const size_t byte_len = t.count * sizeof(float);
        if (!check_status(
                api,
                api->CreateTensorWithDataAsOrtValue(
                    rt.cpu_mem, t.data, byte_len, t.shape, t.rank, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &val))) {
            cleanup_inputs();
            return nullptr;
        }
        in_names.push_back(t.name);
        in_values.push_back(val);
    }

    auto* res = new (std::nothrow) JtlRunResult();
    if (!res) {
        cleanup_inputs();
        set_error("out of memory");
        return nullptr;
    }
    res->api = api;
    res->outputs.assign(n_outputs, nullptr);

    const bool ok = check_status(
        api,
        api->Run(
            holder->session,
            nullptr,
            in_names.data(),
            in_values.data(),
            n_inputs,
            out_names,
            n_outputs,
            res->outputs.data()));
    cleanup_inputs();
    if (!ok) {
        delete res;
        return nullptr;
    }
    return res;
}

int jtl_output(void* res_ptr, size_t index, JtlTensor* out) {
    auto* res = static_cast<JtlRunResult*>(res_ptr);
    if (!res || !out || index >= res->outputs.size()) {
        set_error("invalid output index");
        return -1;
    }
    const OrtApi* api = res->api;
    OrtValue* val = res->outputs[index];
    if (!val) {
        set_error("null output value");
        return -1;
    }
    void* raw = nullptr;
    if (!check_status(api, api->GetTensorMutableData(val, &raw))) return -1;
    OrtTensorTypeAndShapeInfo* info = nullptr;
    if (!check_status(api, api->GetTensorTypeAndShape(val, &info))) return -1;

    size_t rank = 0;
    size_t count = 0;
    bool ok = check_status(api, api->GetDimensionsCount(info, &rank));
    if (ok && rank > 8) {
        set_error("output rank > 8");
        ok = false;
    }
    if (ok) {
        std::memset(out->shape, 0, sizeof(out->shape));
        if (rank > 0) {
            ok = check_status(api, api->GetDimensions(info, out->shape, rank));
        }
    }
    if (ok) {
        ok = check_status(api, api->GetTensorShapeElementCount(info, &count));
    }
    api->ReleaseTensorTypeAndShapeInfo(info);
    if (!ok) return -1;

    out->data = static_cast<float*>(raw);
    out->rank = rank;
    out->count = count;
    return 0;
}

void jtl_release(void* res_ptr) {
    delete static_cast<JtlRunResult*>(res_ptr);
}

/**
 * Bilinear sample of an HWC float32 grid `field[fh, fw, ch]` at normalized (px, py)
 * directly into an NCHW float32 buffer `out_nchw[ch, h, w]`.
 */
void jtl_sample_map_nchw(
    const float* field,
    int fh,
    int fw,
    int ch,
    const float* px,
    int w,
    const float* py,
    int h,
    float* out_nchw
) {
    if (!field || !px || !py || !out_nchw || fh <= 0 || fw <= 0 || ch <= 0 || w <= 0 || h <= 0) return;

    std::vector<int> bx(w), nx(w);
    std::vector<float> dx(w);
    const float max_x = static_cast<float>(fw - 1);
    for (int x = 0; x < w; ++x) {
        float xx = px[x] * static_cast<float>(fw) - 0.5f;
        if (xx < 0.0f) xx = 0.0f;
        else if (xx > max_x) xx = max_x;
        int ix = static_cast<int>(xx);
        bx[x] = ix;
        nx[x] = (ix + 1 < fw) ? (ix + 1) : (fw - 1);
        dx[x] = xx - static_cast<float>(ix);
    }

    const size_t stride_hw = static_cast<size_t>(h) * static_cast<size_t>(w);
    const size_t row_elems = static_cast<size_t>(w) * static_cast<size_t>(ch);
    std::vector<float> row0(row_elems);
    std::vector<float> row1(row_elems);
    int cached_r0 = -1;
    int cached_r1 = -1;

    auto interp_row = [&](int src_y, float* dst) {
        const float* src = field + static_cast<size_t>(src_y) * fw * ch;
        for (int x = 0; x < w; ++x) {
            const float* a = src + static_cast<size_t>(bx[x]) * ch;
            const float* b = src + static_cast<size_t>(nx[x]) * ch;
            const float fx = dx[x];
            const float mx = 1.0f - fx;
            for (int c = 0; c < ch; ++c) {
                dst[static_cast<size_t>(c) * w + x] = a[c] * mx + b[c] * fx;
            }
        }
    };

    const float max_y = static_cast<float>(fh - 1);
    for (int y = 0; y < h; ++y) {
        float yy = py[y] * static_cast<float>(fh) - 0.5f;
        if (yy < 0.0f) yy = 0.0f;
        else if (yy > max_y) yy = max_y;
        const int by = static_cast<int>(yy);
        const int ny = (by + 1 < fh) ? (by + 1) : (fh - 1);
        const float fy = yy - static_cast<float>(by);
        const float my = 1.0f - fy;

        if (by != cached_r0) {
            if (by == cached_r1) {
                std::swap(row0, row1);
                std::swap(cached_r0, cached_r1);
            } else {
                interp_row(by, row0.data());
                cached_r0 = by;
            }
        }
        if (ny != cached_r1) {
            if (ny == cached_r0) {
                std::memcpy(row1.data(), row0.data(), row_elems * sizeof(float));
                cached_r1 = ny;
            } else {
                interp_row(ny, row1.data());
                cached_r1 = ny;
            }
        }

        const float* r0 = row0.data();
        const float* r1 = row1.data();
        const size_t y_off = static_cast<size_t>(y) * w;
        for (int c = 0; c < ch; ++c) {
            const float* p0 = r0 + static_cast<size_t>(c) * w;
            const float* p1 = r1 + static_cast<size_t>(c) * w;
            float* out = out_nchw + static_cast<size_t>(c) * stride_hw + y_off;
            int x = 0;
#ifdef __ARM_NEON
            const float32x4_t vmy = vdupq_n_f32(my);
            const float32x4_t vfy = vdupq_n_f32(fy);
            for (; x + 4 <= w; x += 4) {
                float32x4_t v0 = vld1q_f32(p0 + x);
                float32x4_t v1 = vld1q_f32(p1 + x);
                vst1q_f32(out + x, vmlaq_f32(vmulq_f32(v0, vmy), v1, vfy));
            }
#endif
            for (; x < w; ++x) {
                out[x] = p0[x] * my + p1[x] * fy;
            }
        }
    }
}

namespace {

inline float encode_srgb_scalar(float v) {
    if (v <= 0.0f) return 0.0f;
    if (v >= 1.0f) return 1.0f;
    if (v <= 0.0031308f) return 12.92f * v;
    return 1.055f * std::pow(v, 1.0f / 2.4f) - 0.055f;
}

} // namespace

void jtl_nchw_to_srgb_u16(
    const float* nchw,
    int src_h,
    int src_w,
    int y0,
    int y1,
    int x0,
    int x1,
    uint16_t* out_hwc
) {
    if (!nchw || !out_hwc || y1 <= y0 || x1 <= x0) return;
    const size_t plane = static_cast<size_t>(src_h) * static_cast<size_t>(src_w);
    const float* r_plane = nchw;
    const float* g_plane = nchw + plane;
    const float* b_plane = nchw + 2 * plane;
    const int out_w = x1 - x0;
    for (int y = y0; y < y1; ++y) {
        const size_t row_off = static_cast<size_t>(y) * src_w;
        uint16_t* dst = out_hwc + static_cast<size_t>(y - y0) * out_w * 3;
        for (int x = x0; x < x1; ++x) {
            const size_t idx = row_off + x;
            dst[0] = static_cast<uint16_t>(std::lrintf(encode_srgb_scalar(r_plane[idx]) * 65535.0f));
            dst[1] = static_cast<uint16_t>(std::lrintf(encode_srgb_scalar(g_plane[idx]) * 65535.0f));
            dst[2] = static_cast<uint16_t>(std::lrintf(encode_srgb_scalar(b_plane[idx]) * 65535.0f));
            dst += 3;
        }
    }
}

void jtl_nchw_to_srgb_u8(
    const float* nchw,
    int src_h,
    int src_w,
    int y0,
    int y1,
    int x0,
    int x1,
    uint8_t* out_hwc
) {
    if (!nchw || !out_hwc || y1 <= y0 || x1 <= x0) return;
    const size_t plane = static_cast<size_t>(src_h) * static_cast<size_t>(src_w);
    const float* r_plane = nchw;
    const float* g_plane = nchw + plane;
    const float* b_plane = nchw + 2 * plane;
    const int out_w = x1 - x0;
    for (int y = y0; y < y1; ++y) {
        const size_t row_off = static_cast<size_t>(y) * src_w;
        uint8_t* dst = out_hwc + static_cast<size_t>(y - y0) * out_w * 3;
        for (int x = x0; x < x1; ++x) {
            const size_t idx = row_off + x;
            dst[0] = static_cast<uint8_t>(std::lrintf(encode_srgb_scalar(r_plane[idx]) * 255.0f));
            dst[1] = static_cast<uint8_t>(std::lrintf(encode_srgb_scalar(g_plane[idx]) * 255.0f));
            dst[2] = static_cast<uint8_t>(std::lrintf(encode_srgb_scalar(b_plane[idx]) * 255.0f));
            dst += 3;
        }
    }
}

void jtl_u16_to_u8(const uint16_t* src, uint8_t* dst, size_t count) {
    if (!src || !dst || count == 0) return;
    for (size_t i = 0; i < count; ++i) {
        dst[i] = static_cast<uint8_t>((static_cast<uint32_t>(src[i]) + 128u) / 257u);
    }
}

void jtl_pack_linear_dng_strip(const uint16_t* src_rgb_u16, int rows, int width, uint8_t* out_bytes) {
    if (!src_rgb_u16 || !out_bytes || rows <= 0 || width <= 0) return;
    static uint16_t srgb_to_lin10[65536];
    static std::once_flag lut_once;
    std::call_once(lut_once, []() {
        for (int i = 0; i < 65536; ++i) {
            const float s = static_cast<float>(i) / 65535.0f;
            const float lin = (s <= 0.04045f) ? (s / 12.92f) : std::pow((s + 0.055f) / 1.055f, 2.4f);
            long v = std::lrintf(lin * 1023.0f);
            if (v < 0) v = 0;
            if (v > 1023) v = 1023;
            srgb_to_lin10[i] = static_cast<uint16_t>(v);
        }
    });

    const int samples_per_row = width * 3;
    const int row_bytes = (samples_per_row * 10 + 7) / 8;
    for (int r = 0; r < rows; ++r) {
        const uint16_t* row = src_rgb_u16 + static_cast<size_t>(r) * samples_per_row;
        uint8_t* dst = out_bytes + static_cast<size_t>(r) * row_bytes;
        uint32_t bitbuf = 0;
        int bits = 0;
        int out_i = 0;
        for (int c = 0; c < samples_per_row; ++c) {
            bitbuf = (bitbuf << 10) | srgb_to_lin10[row[c]];
            bits += 10;
            while (bits >= 8) {
                bits -= 8;
                dst[out_i++] = static_cast<uint8_t>((bitbuf >> bits) & 0xFFu);
            }
        }
        if (bits > 0) {
            dst[out_i] = static_cast<uint8_t>((bitbuf << (8 - bits)) & 0xFFu);
        }
    }
}

} // extern "C"
