// 主工程 :infer 独立进程生产版 JNI 桥（6 库精简集：android_armv8.6_1 首选，android_armv8.0_1 兜底）。
// 严禁启动 HTTP/TCP 端口，严禁输出原文或写入任何 trace 文件。
#include <jni.h>
#include "hourchord_llama_core.hpp"
#include "ggml-backend.h"
#include <array>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>

namespace {

constexpr std::array<const char *, 2> VARIANT_ORDER = {
    "android_armv8.6_1",
    "android_armv8.0_1",
};

ggml_backend_reg_t loaded_reg = nullptr;
std::string loaded_variant;

void silent_log(ggml_log_level, const char * s, void *) {
    if (!s) {
        return;
    }
    if (std::strstr(s, "kleidiai: SME enabled")) {
        hc_infer::actual.store(1);
    }
    if (std::strstr(s, "kleidiai: SME disabled")) {
        hc_infer::actual.store(0);
    }
}

bool is_allowed_variant(const std::string & v) {
    for (const char * a : VARIANT_ORDER) {
        if (v == a) {
            return true;
        }
    }
    return false;
}

std::string read_bytes(JNIEnv * env, jbyteArray a, bool allow_empty = false) {
    hc_infer::check(a != nullptr);
    const auto n = env->GetArrayLength(a);
    hc_infer::check((allow_empty ? n >= 0 : n > 0) && n <= 131072);
    if (n == 0) {
        return "";
    }
    std::string s(static_cast<size_t>(n), '\0');
    env->GetByteArrayRegion(a, 0, n, reinterpret_cast<jbyte *>(s.data()));
    hc_infer::check(!env->ExceptionCheck() && s.find('\0') == std::string::npos);
    return s;
}

void load_cpu_variant(const std::string & req_variant) {
    if (loaded_reg) {
        hc_infer::check(req_variant.empty() || loaded_variant == req_variant);
        return;
    }
    if (!req_variant.empty()) {
        hc_infer::check(is_allowed_variant(req_variant));
        const std::string soname = "libggml-cpu-" + req_variant + ".so";
        loaded_reg = ggml_backend_load(soname.c_str());
        hc_infer::check(loaded_reg != nullptr);
        loaded_variant = req_variant;
        return;
    }
    for (const char * candidate : VARIANT_ORDER) {
        const std::string soname = std::string("libggml-cpu-") + candidate + ".so";
        ggml_backend_reg_t reg = ggml_backend_load(soname.c_str());
        if (reg != nullptr) {
            loaded_reg = reg;
            loaded_variant = candidate;
            return;
        }
    }
    throw 1;
}

void load_model(int fd, int mode, const std::string & req_variant, const std::string & pub) {
    // 6 库精简集固定禁用 SME（mode == 0）。
    hc_infer::check(fd >= 0 && mode == 0);
    hc_infer::check(req_variant.empty() || is_allowed_variant(req_variant));
    hc_infer::check(loaded_variant.empty() || req_variant.empty() || loaded_variant == req_variant);
    hc_infer::check(setenv("GGML_KLEIDIAI_SME", "0", 1) == 0);
    llama_log_set(silent_log, nullptr);
    ggml_log_set(silent_log, nullptr);
    load_cpu_variant(req_variant);
    llama_backend_init();
    hc_infer::initialized = true;
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_extra_bufts = true;
    mp.progress_callback = hc_infer::progress;
    const std::string path = "/proc/self/fd/" + std::to_string(fd);
    hc_infer::model.reset(llama_model_load_from_file(path.c_str(), mp));
    hc_infer::check(bool(hc_infer::model) && hc_infer::actual.load() != 1);
    if (hc_infer::actual.load() == -1) {
        // 未触发 KleidiAI SME 日志的老机架构安全归一为禁用 SME。
        hc_infer::actual.store(0);
    }
    hc_infer::prefix = hc_infer::tokenize(pub, hc_infer::MAX_LIMIT);
    hc_infer::check(hc_infer::prefix.size() == hc_infer::EXPECTED_PREFIX_TOKENS);
}

}  // namespace

#define HC(name) Java_com_hourchord_android_NativeLocalInferBackend_##name

extern "C" JNIEXPORT void JNICALL HC(nativeBegin)(JNIEnv *, jobject) {
    hc_infer::cancelled.store(false);
}

extern "C" JNIEXPORT void JNICALL HC(nativeCancel)(JNIEnv *, jobject) {
    hc_infer::cancelled.store(true);
}

extern "C" JNIEXPORT void JNICALL HC(nativeUnload)(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(hc_infer::execution);
    hc_infer::reset_runtime();
}

extern "C" JNIEXPORT jlong JNICALL HC(nativeCounts)(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(hc_infer::execution);
    return (static_cast<jlong>(hc_infer::input_tokens) << 32) | static_cast<uint32_t>(hc_infer::sampled_tokens);
}

extern "C" JNIEXPORT jint JNICALL HC(nativeMode)(JNIEnv *, jobject) {
    return hc_infer::actual.load();
}

extern "C" JNIEXPORT jstring JNICALL HC(nativeVariant)(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(hc_infer::execution);
    return env->NewStringUTF(loaded_variant.c_str());
}

extern "C" JNIEXPORT jbyteArray JNICALL HC(nativeRun)(
    JNIEnv * env,
    jobject,
    jint fd,
    jint mode,
    jbyteArray variant,
    jint threads,
    jint max_tokens,
    jbyteArray pub,
    jbyteArray input,
    jbyteArray grammar
) {
    std::lock_guard<std::mutex> lock(hc_infer::execution);
    hc_infer::input_tokens = hc_infer::sampled_tokens = 0;
    try {
        const std::string req_variant = read_bytes(env, variant, true);
        if (!hc_infer::model) {
            load_model(fd, mode, req_variant, read_bytes(env, pub));
        }
        hc_infer::check(mode == 0 && hc_infer::actual.load() == 0);
        hc_infer::check(req_variant.empty() || loaded_variant == req_variant);
        const std::string data = hc_infer::generate(
            read_bytes(env, input),
            read_bytes(env, grammar),
            threads,
            max_tokens,
            hc_infer::actual.load()
        );
        auto result = env->NewByteArray(static_cast<jsize>(data.size()));
        if (result) {
            env->SetByteArrayRegion(
                result,
                0,
                static_cast<jsize>(data.size()),
                reinterpret_cast<const jbyte *>(data.data())
            );
        }
        return result;
    } catch (hc_infer::Limit limit) {
        hc_infer::reset_runtime();
        const auto code = static_cast<jbyte>(limit);
        auto result = env->NewByteArray(1);
        if (result) {
            env->SetByteArrayRegion(result, 0, 1, &code);
        }
        return result;
    } catch (...) {
        hc_infer::reset_runtime();
        return nullptr;
    }
}
