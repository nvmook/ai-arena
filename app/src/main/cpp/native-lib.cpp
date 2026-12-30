#include <jni.h>
#include "llama.h"

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <mutex>
#include <limits>
#include <string>
#include <vector>

namespace {
std::mutex g_mutex;
llama_model* g_model = nullptr;
llama_context* g_context = nullptr;
const llama_vocab* g_vocab = nullptr;
int32_t g_prompt_tokens = 0;
int32_t g_generated_tokens = 0;
double g_ttft_ms = 0.0;
double g_generation_ms = 0.0;
std::string g_last_error;

void unload_locked() {
    if (g_context) {
        llama_free(g_context);
        g_context = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_vocab = nullptr;
    g_prompt_tokens = 0;
    g_generated_tokens = 0;
    g_ttft_ms = 0.0;
    g_generation_ms = 0.0;
}

void append_utf8(std::string& out, uint32_t cp) {
    if (cp <= 0x7F) {
        out.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7FF) {
        out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else if (cp <= 0xFFFF) {
        out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else {
        out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    }
}

std::string from_jstring(JNIEnv* env, jstring value) {
    if (!value) return {};
    const jsize length = env->GetStringLength(value);
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (!chars) return {};

    std::string result;
    result.reserve(static_cast<size_t>(length) * 3);
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < length) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                ++i;
            }
        }
        append_utf8(result, cp);
    }
    env->ReleaseStringChars(value, chars);
    return result;
}

jstring to_jstring(JNIEnv* env, const std::string& value) {
    std::vector<jchar> utf16;
    utf16.reserve(value.size());
    const auto* bytes = reinterpret_cast<const unsigned char*>(value.data());
    size_t i = 0;
    while (i < value.size()) {
        uint32_t cp = 0xFFFD;
        const unsigned char lead = bytes[i];
        size_t count = 1;
        if (lead < 0x80) {
            cp = lead;
        } else if ((lead & 0xE0) == 0xC0 && i + 1 < value.size()) {
            cp = ((lead & 0x1F) << 6) | (bytes[i + 1] & 0x3F);
            count = 2;
        } else if ((lead & 0xF0) == 0xE0 && i + 2 < value.size()) {
            cp = ((lead & 0x0F) << 12) | ((bytes[i + 1] & 0x3F) << 6) | (bytes[i + 2] & 0x3F);
            count = 3;
        } else if ((lead & 0xF8) == 0xF0 && i + 3 < value.size()) {
            cp = ((lead & 0x07) << 18) | ((bytes[i + 1] & 0x3F) << 12) |
                 ((bytes[i + 2] & 0x3F) << 6) | (bytes[i + 3] & 0x3F);
            count = 4;
        }
        i += count;
        if (cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) cp = 0xFFFD;
        if (cp <= 0xFFFF) {
            utf16.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        }
    }
    const jchar empty = 0;
    const jchar* data = utf16.empty() ? &empty : utf16.data();
    return env->NewString(data, static_cast<jsize>(utf16.size()));
}

bool process_prompt_tokens(const std::vector<llama_token>& tokens, llama_batch_ext* batch) {
    const int32_t capacity = static_cast<int32_t>(std::max<uint32_t>(1, std::min(
        llama_n_batch(g_context), llama_n_ubatch(g_context))));
    for (int32_t start = 0; start < static_cast<int32_t>(tokens.size()); start += capacity) {
        const int32_t count = std::min(capacity, static_cast<int32_t>(tokens.size()) - start);
        llama_batch_ext_clear(batch);
        for (int32_t i = 0; i < count; ++i) {
            const int32_t index = llama_batch_ext_add_token(batch, 0, tokens[static_cast<size_t>(start + i)]);
            if (index < 0) {
                g_last_error = "llama.cpp batch capacity exceeded";
                return false;
            }
            const llama_pos position = start + i;
            if (!llama_batch_ext_set_pos(batch, index, &position)) {
                g_last_error = "Could not set prompt token position";
                return false;
            }
        }
        if (start + count == static_cast<int32_t>(tokens.size()) &&
            !llama_batch_ext_set_output_logits(batch, count - 1, true)) {
            g_last_error = "Could not request prompt logits";
            return false;
        }
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            g_last_error = "Prompt evaluation failed";
            return false;
        }
    }
    return true;
}
} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_dev_aiarena_NativeBridge_nativeInit(JNIEnv* env, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_mutex);
    llama_backend_init();
    return to_jstring(env, std::string("llama.cpp ready | ") + llama_print_system_info());
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_aiarena_NativeBridge_nativeLoadModel(
        JNIEnv* env, jobject /* thiz */, jstring model_path, jint context_size, jint threads) {
    std::lock_guard<std::mutex> lock(g_mutex);
    unload_locked();
    g_last_error.clear();

    const std::string path = from_jstring(env, model_path);
    if (path.empty()) return to_jstring(env, "Model path is empty");

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0; // stable CPU baseline for the first Android version
    g_model = llama_model_load_from_file(path.c_str(), model_params);
    if (!g_model) {
        g_last_error = "llama.cpp could not load this GGUF file";
        return to_jstring(env, g_last_error);
    }

    llama_context_params context_params = llama_context_default_params();
    const int32_t train_context = llama_model_n_ctx_train(g_model);
    const uint32_t requested = static_cast<uint32_t>(std::max(256, static_cast<int>(context_size)));
    const uint32_t effective = train_context > 0
        ? std::min(requested, static_cast<uint32_t>(train_context)) : requested;
    context_params.n_ctx = effective;
    context_params.n_batch = std::min<uint32_t>(512, effective);
    context_params.n_ubatch = std::min<uint32_t>(512, effective);
    const int safe_threads = std::max(1, std::min(8, static_cast<int>(threads)));
    context_params.n_threads = safe_threads;
    context_params.n_threads_batch = safe_threads;

    g_context = llama_init_from_model(g_model, context_params);
    if (!g_context) {
        unload_locked();
        g_last_error = "llama.cpp could not allocate the inference context; reduce context size or choose a smaller model";
        return to_jstring(env, g_last_error);
    }
    g_vocab = llama_model_get_vocab(g_model);
    return to_jstring(env, "");
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_aiarena_NativeBridge_nativeGenerate(
        JNIEnv* env, jobject /* thiz */, jstring prompt_value, jint max_tokens) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_last_error.clear();
    g_prompt_tokens = 0;
    g_generated_tokens = 0;
    g_ttft_ms = 0.0;
    g_generation_ms = 0.0;

    if (!g_model || !g_context || !g_vocab) {
        g_last_error = "No GGUF model is loaded";
        return to_jstring(env, "");
    }
    const std::string prompt = from_jstring(env, prompt_value);
    if (prompt.empty()) {
        g_last_error = "Prompt is empty";
        return to_jstring(env, "");
    }

    const auto started = std::chrono::steady_clock::now();
    std::string formatted_prompt = prompt;
    if (const char* chat_template = llama_model_chat_template(g_model, nullptr)) {
        llama_chat_message message{};
        message.role = "user";
        message.content = prompt.c_str();
        const size_t initial_capacity = std::max<size_t>(4096, prompt.size() * 4 + 512);
        if (initial_capacity > static_cast<size_t>(INT32_MAX)) {
            g_last_error = "Prompt is too large to format";
            return to_jstring(env, "");
        }
        std::vector<char> formatted(initial_capacity);
        int32_t formatted_size = llama_chat_apply_template(
            chat_template, &message, 1, true, formatted.data(), static_cast<int32_t>(formatted.size()));
        if (formatted_size < 0) {
            g_last_error = "Could not apply the GGUF chat template";
            return to_jstring(env, "");
        }
        if (static_cast<size_t>(formatted_size) >= formatted.size()) {
            formatted.resize(static_cast<size_t>(formatted_size) + 1);
            formatted_size = llama_chat_apply_template(
                chat_template, &message, 1, true, formatted.data(), static_cast<int32_t>(formatted.size()));
            if (formatted_size < 0 || static_cast<size_t>(formatted_size) >= formatted.size()) {
                g_last_error = "GGUF chat template output exceeded the formatting buffer";
                return to_jstring(env, "");
            }
        }
        formatted_prompt.assign(formatted.data(), static_cast<size_t>(formatted_size));
    }

    const int32_t required_result = llama_tokenize(
        g_vocab, formatted_prompt.c_str(), static_cast<int32_t>(formatted_prompt.size()), nullptr, 0, true, true);
    if (required_result >= 0 || required_result == std::numeric_limits<int32_t>::min()) {
        g_last_error = "Could not tokenize prompt";
        return to_jstring(env, "");
    }
    const int32_t required = -required_result;
    std::vector<llama_token> prompt_tokens(static_cast<size_t>(required));
    const int32_t tokenized = llama_tokenize(
        g_vocab, formatted_prompt.c_str(), static_cast<int32_t>(formatted_prompt.size()),
        prompt_tokens.data(), static_cast<int32_t>(prompt_tokens.size()), true, true);
    if (tokenized <= 0) {
        g_last_error = "Prompt tokenization failed";
        return to_jstring(env, "");
    }
    prompt_tokens.resize(static_cast<size_t>(tokenized));
    g_prompt_tokens = tokenized;

    const int limit = std::max(1, std::min(512, static_cast<int>(max_tokens)));
    if (static_cast<uint64_t>(tokenized) + static_cast<uint64_t>(limit) > llama_n_ctx(g_context)) {
        g_last_error = "Prompt plus generation limit exceeds context size";
        return to_jstring(env, "");
    }

    llama_memory_clear(llama_get_memory(g_context), true);
    llama_batch_ext* batch = llama_batch_ext_init(g_context);
    if (!batch) {
        g_last_error = "Could not allocate llama.cpp batch";
        return to_jstring(env, "");
    }
    if (!process_prompt_tokens(prompt_tokens, batch)) {
        llama_batch_ext_free(batch);
        return to_jstring(env, "");
    }

    std::string output;
    output.reserve(static_cast<size_t>(std::max(64, limit * 8)));
    auto sampler_params = llama_sampler_chain_default_params();
    llama_sampler* sampler = llama_sampler_chain_init(sampler_params);
    if (!sampler) {
        llama_batch_ext_free(batch);
        g_last_error = "Could not initialize greedy sampler";
        return to_jstring(env, "");
    }
    llama_sampler* greedy = llama_sampler_init_greedy();
    if (!greedy) {
        llama_sampler_free(sampler);
        llama_batch_ext_free(batch);
        g_last_error = "Could not create greedy sampler";
        return to_jstring(env, "");
    }
    llama_sampler_chain_add(sampler, greedy);
    const auto generation_start = std::chrono::steady_clock::now();

    for (int i = 0; i < limit; ++i) {
        const llama_token next_token = llama_sampler_sample(sampler, g_context, -1);
        if (llama_vocab_is_eog(g_vocab, next_token)) break;

        char piece[512];
        const int32_t piece_size = llama_token_to_piece(
            g_vocab, next_token, piece, static_cast<int32_t>(sizeof(piece)), 0, true);
        if (piece_size < 0) {
            g_last_error = "Could not convert generated token to text";
            break;
        }
        if (piece_size > 0) output.append(piece, static_cast<size_t>(piece_size));
        if (g_generated_tokens == 0) {
            const auto first_token_time = std::chrono::steady_clock::now();
            g_ttft_ms = std::chrono::duration<double, std::milli>(first_token_time - started).count();
        }
        ++g_generated_tokens;

        if (i + 1 < limit) {
            llama_batch_ext_clear(batch);
            const int32_t index = llama_batch_ext_add_token(batch, 0, next_token);
            if (index < 0) {
                g_last_error = "Could not add generated token to batch";
                break;
            }
            const llama_pos position = tokenized + i;
            if (!llama_batch_ext_set_pos(batch, index, &position) ||
                !llama_batch_ext_set_output_logits(batch, index, true)) {
                g_last_error = "Could not configure generated token batch";
                break;
            }
            if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
                g_last_error = "Token decoding failed";
                break;
            }
        }
    }

    const auto generation_end = std::chrono::steady_clock::now();
    llama_sampler_free(sampler);
    llama_batch_ext_free(batch);
    g_generation_ms = std::chrono::duration<double, std::milli>(generation_end - generation_start).count();
    return to_jstring(env, output);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_aiarena_NativeBridge_nativeUnload(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_mutex);
    unload_locked();
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_aiarena_NativeBridge_nativeLastError(JNIEnv* env, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return to_jstring(env, g_last_error);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_aiarena_NativeBridge_nativePromptTokens(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_prompt_tokens;
}
extern "C" JNIEXPORT jint JNICALL
Java_dev_aiarena_NativeBridge_nativeGeneratedTokens(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_generated_tokens;
}
extern "C" JNIEXPORT jdouble JNICALL
Java_dev_aiarena_NativeBridge_nativeTtftMs(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_ttft_ms;
}
extern "C" JNIEXPORT jdouble JNICALL
Java_dev_aiarena_NativeBridge_nativeGenerationMs(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_generation_ms;
}
