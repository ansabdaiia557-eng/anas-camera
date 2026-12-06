#include <jni.h>
#include <android/bitmap.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <mutex>
#include <cstdint>
#include <cstring>
#include "net.h"
#ifdef NCNN_VULKAN
#include "gpu.h"
#endif

#define LOG_TAG "sr"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

// How a model wants its input. The three families in the bundle are not interchangeable:
// the Real-ESRGAN family takes three planes in 0..1, RealCUGAN trims a border and needs the
// caller to pad it back, and SRMD wants the noise level baked in as sixteen extra planes.
#define KIND_PLAIN 0
#define KIND_CUGAN 1
#define KIND_SRMD  2

static ncnn::Net g_net;
static std::mutex g_mtx;
static bool g_loaded = false;
static bool g_gpu = false;
static AAssetManager* g_mgr = nullptr;

static char g_param[96] = {0};
static char g_bin[96] = {0};
static char g_in[32] = {0};
static char g_out[32] = {0};
static int g_scale = 4;
static int g_kind = KIND_PLAIN;

static bool loadWith(bool gpu) {
    g_net.clear();
    g_net.opt.use_vulkan_compute = gpu;
    g_net.opt.num_threads = 4;
    g_net.opt.use_packing_layout = false;
    g_net.opt.use_fp16_packed = false;
    g_net.opt.use_fp16_storage = true;
    g_net.opt.use_fp16_arithmetic = true;
    if (g_net.load_param(g_mgr, g_param) != 0) return false;
    if (g_net.load_model(g_mgr, g_bin) != 0) return false;
    g_gpu = gpu;
    return true;
}

static inline float at(const ncnn::Mat& m, int c, int i) {
    const unsigned char* p = (const unsigned char*)m.channel(c);
    if (m.elemsize == 4) return ((const float*)p)[i];
    return (float)((const __fp16*)p)[i];
}

// CUGAN trims (19 * scale) pixels off each side of its own output; we pad by 19 first so the
// result is exactly scale times the tile.
#define CUGAN_PAD 19

static bool runTile(const ncnn::Mat& in, int w, int h, void* op, size_t stride) {
    ncnn::Extractor ex = g_net.create_extractor();
    ex.set_light_mode(true);
    ex.input(g_in, in);
    ncnn::Mat out;
    if (ex.extract(g_out, out) != 0 || out.c < 3 || out.elempack != 1) {
        LOGE("extract failed w=%d h=%d c=%d pack=%d gpu=%d", w, h, out.c, out.elempack, (int)g_gpu);
        return false;
    }
    const int s = g_scale;
    // Where the real tile sits inside what the model returned. The models trim their own
    // border and how much they trim differs (RealCUGAN takes five pixels a side on top of the
    // nineteen we pad), so the crop is centred on the actual output rather than assumed.
    if (out.w < w * s || out.h < h * s) {
        LOGE("model returned %d x %d, needed at least %d x %d", out.w, out.h, w * s, h * s);
        return false;
    }
    const int ox = (out.w - w * s) / 2;
    const int oy = (out.h - h * s) / 2;
    for (int y = 0; y < h * s; y++) {
        uint32_t* row = (uint32_t*)((uint8_t*)op + (size_t)y * stride);
        const int sy = oy + y;
        for (int x = 0; x < w * s; x++) {
            const int sx = ox + x;
            int r = (int)(at(out, 0, sy * out.w + sx) * 255.f + 0.5f);
            int g = (int)(at(out, 1, sy * out.w + sx) * 255.f + 0.5f);
            int b = (int)(at(out, 2, sy * out.w + sx) * 255.f + 0.5f);
            r = r < 0 ? 0 : (r > 255 ? 255 : r);
            g = g < 0 ? 0 : (g > 255 ? 255 : g);
            b = b < 0 ? 0 : (b > 255 ? 255 : b);
            row[x] = 0xff000000u | ((uint32_t)r << 16) | ((uint32_t)g << 8) | (uint32_t)b;
        }
    }
    return true;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_anas_camera_SrEngine_nativeLoad(JNIEnv* env, jclass clazz, jobject assetManager,
                                         jstring paramPath, jstring binPath,
                                         jstring inBlob, jstring outBlob,
                                         jint scale, jint kind) {
    std::lock_guard<std::mutex> lock(g_mtx);
    g_mgr = AAssetManager_fromJava(env, assetManager);
    if (!g_mgr) return -10;
    const char* p = env->GetStringUTFChars(paramPath, nullptr);
    const char* b = env->GetStringUTFChars(binPath, nullptr);
    const char* i = env->GetStringUTFChars(inBlob, nullptr);
    const char* o = env->GetStringUTFChars(outBlob, nullptr);
    strncpy(g_param, p, sizeof(g_param) - 1);
    strncpy(g_bin, b, sizeof(g_bin) - 1);
    strncpy(g_in, i, sizeof(g_in) - 1);
    strncpy(g_out, o, sizeof(g_out) - 1);
    env->ReleaseStringUTFChars(paramPath, p);
    env->ReleaseStringUTFChars(binPath, b);
    env->ReleaseStringUTFChars(inBlob, i);
    env->ReleaseStringUTFChars(outBlob, o);
    g_scale = scale < 1 ? 1 : (scale > 4 ? 4 : scale);
    g_kind = kind;
    g_loaded = false;
#ifdef NCNN_VULKAN
    int gpus = ncnn::get_gpu_count();
    if (gpus > 0 && loadWith(true)) {
        g_loaded = true;
        return 0;
    }
#endif
    if (!loadWith(false)) return -1;
    g_loaded = true;
    return 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_anas_camera_SrEngine_nativeGpu(JNIEnv* env, jclass clazz) {
    return g_gpu ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_anas_camera_SrEngine_nativeTile(JNIEnv* env, jclass clazz, jobject inBmp, jobject outBmp) {
    AndroidBitmapInfo ii;
    AndroidBitmapInfo oi;
    if (AndroidBitmap_getInfo(env, inBmp, &ii) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_getInfo(env, outBmp, &oi) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (ii.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return JNI_FALSE;
    if (oi.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return JNI_FALSE;
    const int w = (int)ii.width;
    const int h = (int)ii.height;
    const int s = g_scale;
    if ((int)oi.width != w * s || (int)oi.height != h * s) return JNI_FALSE;

    void* ip = nullptr;
    void* op = nullptr;
    if (AndroidBitmap_lockPixels(env, inBmp, &ip) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, outBmp, &op) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, inBmp);
        return JNI_FALSE;
    }

    // ARGB_8888 in memory is BGRA byte order: the int is 0xAARRGGBB. The weights take 0..1
    // input, so the scale is applied here and undone on the way out.
    const int pad = (g_kind == KIND_CUGAN) ? CUGAN_PAD : 0;
    const int pw = w + 2 * pad;
    const int ph = h + 2 * pad;
    const int planes = (g_kind == KIND_SRMD) ? 19 : 3;
    ncnn::Mat in(pw, ph, planes);
    {
        float* pr = in.channel(0);
        float* pg = in.channel(1);
        float* pb = in.channel(2);
        for (int y = 0; y < ph; y++) {
            // reflect the edge for the CUGAN border so the padding is not a black frame
            int sy = y - pad;
            if (sy < 0) sy = -sy;
            if (sy >= h) sy = 2 * (h - 1) - sy;
            if (sy < 0) sy = 0;
            if (sy >= h) sy = h - 1;
            const uint32_t* row = (const uint32_t*)((const uint8_t*)ip + (size_t)sy * ii.stride);
            for (int x = 0; x < pw; x++) {
                int sx = x - pad;
                if (sx < 0) sx = -sx;
                if (sx >= w) sx = 2 * (w - 1) - sx;
                if (sx < 0) sx = 0;
                if (sx >= w) sx = w - 1;
                const uint32_t p = row[sx];
                const int j = y * pw + x;
                pr[j] = (float)((p >> 16) & 0xff) / 255.f;
                pg[j] = (float)((p >> 8) & 0xff) / 255.f;
                pb[j] = (float)(p & 0xff) / 255.f;
            }
        }
        // SRMD carries the noise level as extra planes; 3/255 is its own default of "medium"
        for (int c = 3; c < planes; c++) {
            float* pc = in.channel(c);
            for (int j = 0; j < pw * ph; j++) pc[j] = 3.f / 255.f;
        }
    }

    bool ok = false;
    {
        std::lock_guard<std::mutex> lock(g_mtx);
        if (g_loaded) {
            ok = runTile(in, w, h, op, oi.stride);
#ifdef NCNN_VULKAN
            if (!ok && g_gpu) {
                LOGE("gpu tile failed, falling back to cpu");
                if (loadWith(false)) ok = runTile(in, w, h, op, oi.stride);
            }
#endif
        }
    }

    AndroidBitmap_unlockPixels(env, outBmp);
    AndroidBitmap_unlockPixels(env, inBmp);
    return ok ? JNI_TRUE : JNI_FALSE;
}
