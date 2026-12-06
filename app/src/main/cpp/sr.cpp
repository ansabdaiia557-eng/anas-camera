#include <jni.h>
#include <android/bitmap.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <mutex>
#include <cstdint>
#include "net.h"
#ifdef NCNN_VULKAN
#include "gpu.h"
#endif

#define LOG_TAG "sr"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

static ncnn::Net g_net;
static std::mutex g_mtx;
static bool g_loaded = false;
static bool g_gpu = false;
static AAssetManager* g_mgr = nullptr;

// Load the network, on the GPU when there is one and on the CPU otherwise.
//
// Vulkan is the difference between the 52.5 seconds v28 measured on his phone and the
// seconds the other apps report: this network is a hundred-odd convolutions and a phone
// CPU does them one at a time. Nothing is claimed until his own device prints the number.
static bool loadWith(bool gpu) {
    g_net.clear();
    g_net.opt.use_vulkan_compute = gpu;
    g_net.opt.num_threads = 4;
    // packing off on purpose: the output is read plane by plane, and a packed layout would
    // need a different read path for no gain at these tile sizes
    g_net.opt.use_packing_layout = false;
    g_net.opt.use_fp16_packed = false;
    g_net.opt.use_fp16_storage = true;
    g_net.opt.use_fp16_arithmetic = true;
    if (g_net.load_param(g_mgr, "models/realesrgan-x4plus.param") != 0) return false;
    if (g_net.load_model(g_mgr, "models/realesrgan-x4plus.bin") != 0) return false;
    g_gpu = gpu;
    return true;
}

static inline float at(const ncnn::Mat& m, int c, int i) {
    const unsigned char* p = (const unsigned char*)m.channel(c);
    if (m.elemsize == 4) return ((const float*)p)[i];
    return (float)((const __fp16*)p)[i];
}

// One tile through the loaded net. Returns false on a bad extract so the caller can decide
// whether to retry on the other device.
static bool runTile(const ncnn::Mat& in, int w, int h, void* op, size_t stride) {
    ncnn::Extractor ex = g_net.create_extractor();
    ex.set_light_mode(true);
    ex.input("data", in);
    ncnn::Mat out;
    if (ex.extract("output", out) != 0 || out.w != w * 4 || out.h != h * 4 ||
        out.c < 3 || out.elempack != 1) {
        LOGE("extract failed w=%d h=%d c=%d pack=%d got=%d x %d gpu=%d",
             w, h, out.c, out.elempack, out.w, out.h, (int)g_gpu);
        return false;
    }
    const int ow = out.w;
    for (int y = 0; y < out.h; y++) {
        uint32_t* row = (uint32_t*)((uint8_t*)op + (size_t)y * stride);
        for (int x = 0; x < ow; x++) {
            int r = (int)(at(out, 0, y * ow + x) * 255.f + 0.5f);
            int g = (int)(at(out, 1, y * ow + x) * 255.f + 0.5f);
            int b = (int)(at(out, 2, y * ow + x) * 255.f + 0.5f);
            r = r < 0 ? 0 : (r > 255 ? 255 : r);
            g = g < 0 ? 0 : (g > 255 ? 255 : g);
            b = b < 0 ? 0 : (b > 255 ? 255 : b);
            row[x] = 0xff000000u | ((uint32_t)r << 16) | ((uint32_t)g << 8) | (uint32_t)b;
        }
    }
    return true;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_anas_camera_SrEngine_nativeLoad(JNIEnv* env, jclass clazz, jobject assetManager) {
    std::lock_guard<std::mutex> lock(g_mtx);
    if (g_loaded) return 0;
    g_mgr = AAssetManager_fromJava(env, assetManager);
    if (!g_mgr) return -10;
#ifdef NCNN_VULKAN
    int gpus = ncnn::get_gpu_count();
    LOGI("vulkan build, gpus=%d", gpus);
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
    if ((int)oi.width != w * 4 || (int)oi.height != h * 4) return JNI_FALSE;

    void* ip = nullptr;
    void* op = nullptr;
    if (AndroidBitmap_lockPixels(env, inBmp, &ip) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (AndroidBitmap_lockPixels(env, outBmp, &op) != ANDROID_BITMAP_RESULT_SUCCESS) {
        AndroidBitmap_unlockPixels(env, inBmp);
        return JNI_FALSE;
    }

    // ARGB_8888 in memory is BGRA byte order: the int is 0xAARRGGBB.
    // The weights in models/ are the original PyTorch weights, checked value for value, and
    // that network takes 0..1 input. Feeding it 0..255 makes it return a clipped white mess,
    // so the scale is applied here and undone on the way out.
    ncnn::Mat in(w, h, 3);
    {
        float* pr = in.channel(0);
        float* pg = in.channel(1);
        float* pb = in.channel(2);
        for (int y = 0; y < h; y++) {
            const uint32_t* row = (const uint32_t*)((const uint8_t*)ip + (size_t)y * ii.stride);
            for (int x = 0; x < w; x++) {
                const uint32_t p = row[x];
                pr[y * w + x] = (float)((p >> 16) & 0xff) / 255.f;
                pg[y * w + x] = (float)((p >> 8) & 0xff) / 255.f;
                pb[y * w + x] = (float)(p & 0xff) / 255.f;
            }
        }
    }

    bool ok = false;
    {
        std::lock_guard<std::mutex> lock(g_mtx);
        if (g_loaded) {
            ok = runTile(in, w, h, op, oi.stride);
#ifdef NCNN_VULKAN
            // A GPU that refuses this network once is not going to start working: drop to the
            // CPU for the rest of the run rather than fail the photo.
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
