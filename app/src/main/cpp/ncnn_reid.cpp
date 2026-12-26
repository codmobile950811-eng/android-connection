// JNI wrapper: person re-identification network (OSNet-AIN x0.25, input 128x256, output 512-d) with NCNN.
#include <jni.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include <string>
#include <vector>

#include "net.h"
#include "gpu.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "VocReid", __VA_ARGS__)

namespace {
struct RCtx {
    ncnn::Net net;
    bool vulkan = false;
    std::string info;
};
bool g_reidGpuInit = false;
const int RW = 128, RH = 256;                       // network input: width 128, height 256
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_thadinana_cam_NcnnReid_nCreate(JNIEnv* env, jclass, jobject assetManager, jstring jparam, jstring jbin,
                                             jboolean useVulkan) {
    AAssetManager* mgr = AAssetManager_fromJava(env, assetManager);
    if (!mgr) return 0;
    const char* param = env->GetStringUTFChars(jparam, nullptr);
    const char* bin = env->GetStringUTFChars(jbin, nullptr);
    RCtx* c = new RCtx();
    bool gpu = false;
    if (useVulkan) {
        if (!g_reidGpuInit) { ncnn::create_gpu_instance(); g_reidGpuInit = true; }   // create_gpu_instance() is idempotent
        gpu = ncnn::get_gpu_count() > 0;
    }
    c->net.opt.use_vulkan_compute = gpu;
    c->net.opt.use_fp16_packed = true;
    c->net.opt.use_fp16_storage = true;
    c->net.opt.use_fp16_arithmetic = false;
    c->net.opt.num_threads = 2;
    int r1 = c->net.load_param(mgr, param);
    int r2 = r1 == 0 ? c->net.load_model(mgr, bin) : -1;
    env->ReleaseStringUTFChars(jparam, param);
    env->ReleaseStringUTFChars(jbin, bin);
    if (r1 != 0 || r2 != 0) {
        LOG("reid load failed %d %d", r1, r2);
        delete c;
        return 0;
    }
    c->vulkan = gpu;
    c->info = gpu ? "vulkan" : "cpu";
    LOG("reid model loaded (%s)", c->info.c_str());
    return reinterpret_cast<jlong>(c);
}

JNIEXPORT jstring JNICALL
Java_com_thadinana_cam_NcnnReid_nInfo(JNIEnv* env, jclass, jlong h) {
    RCtx* c = reinterpret_cast<RCtx*>(h);
    return env->NewStringUTF(c ? c->info.c_str() : "");
}

// argb = a person crop (any size). Returns the raw feature vector (not normalised) or null.
JNIEXPORT jfloatArray JNICALL
Java_com_thadinana_cam_NcnnReid_nEmbed(JNIEnv* env, jclass, jlong h, jintArray argb, jint w, jint hh) {
    RCtx* c = reinterpret_cast<RCtx*>(h);
    if (!c || w <= 0 || hh <= 0) return nullptr;
    jint* px = env->GetIntArrayElements(argb, nullptr);
    std::vector<unsigned char> rgb((size_t)w * hh * 3);
    for (int i = 0; i < w * hh; i++) {
        unsigned int p = (unsigned int)px[i];
        rgb[i * 3 + 0] = (p >> 16) & 0xFF;
        rgb[i * 3 + 1] = (p >> 8) & 0xFF;
        rgb[i * 3 + 2] = p & 0xFF;
    }
    env->ReleaseIntArrayElements(argb, px, JNI_ABORT);

    ncnn::Mat in = ncnn::Mat::from_pixels_resize(rgb.data(), ncnn::Mat::PIXEL_RGB, w, hh, RW, RH);
    const float mean[3] = {0.485f * 255.f, 0.456f * 255.f, 0.406f * 255.f};
    const float norm[3] = {1.f / (0.229f * 255.f), 1.f / (0.224f * 255.f), 1.f / (0.225f * 255.f)};
    in.substract_mean_normalize(mean, norm);

    ncnn::Extractor ex = c->net.create_extractor();
    ex.input("in0", in);
    ncnn::Mat out;
    if (ex.extract("out0", out) != 0) return nullptr;
    ncnn::Mat flat = out.reshape(out.w * out.h * out.c);
    int n = flat.w;
    if (n <= 0) return nullptr;
    jfloatArray arr = env->NewFloatArray(n);
    if (!arr) return nullptr;
    env->SetFloatArrayRegion(arr, 0, n, (const float*)flat.data);
    return arr;
}

JNIEXPORT void JNICALL
Java_com_thadinana_cam_NcnnReid_nDestroy(JNIEnv*, jclass, jlong h) {
    RCtx* c = reinterpret_cast<RCtx*>(h);
    if (c) { c->net.clear(); delete c; }
}

}  // extern "C"
