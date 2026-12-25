// hymt_bridge.cpp
// 面向腾讯混元 Hy-MT1.5-1.8B-1.25bit（STQ_0 量化内核）的精简、确定性本地推理桥接层。
//
// 为什么不用官方 libai-chat.so 的 processUserPrompt：
// 实测官方 libai-chat.so 内部调用 common_chat_format_single(use_jinja=false)，
// 对 Hy-MT 的内嵌 Jinja 模板会输出顺序错误的字符串（文本被放在 <｜hy_User｜> 之前、且缺少 <｜hy_Assistant｜>），
// 导致模型复读 <｜hy_User｜> 与无意义英文单词。改用正确模板实测为：
//   <｜hy_begin▁of▁sentence｜><｜hy_User｜>{prompt}<｜hy_Assistant｜>
// 该格式在真实权重下翻译干净准确、遇 EOG 自动停止。
//
// 特性：
//   1. 每次翻译独立单轮：翻译前清空 KV cache 并重置 sampler，杜绝多轮历史串扰。
//   2. 原生级取消：abort_callback + 原子布尔标志，立即中止进行中的 llama_decode。
//   3. 增量 UTF-8 字节拼装：多字节汉字跨 token 凑齐完整字符后再交付上层，绝不输出乱码。
//   4. 严格 ABI 对齐官方预编译 libllama.so（反汇编确认的 72B/136B/56B 结构偏移）。
//   5. 核心逻辑为纯 C 接口，Linux 测试与 Android JNI 共用同一份实现。

#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#ifdef __ANDROID__
#include <jni.h>
#include <android/log.h>
#define HB_LOG_TAG "HyMtNative"
#define HB_LOGI(...) __android_log_print(ANDROID_LOG_INFO, HB_LOG_TAG, __VA_ARGS__)
#define HB_LOGW(...) __android_log_print(ANDROID_LOG_WARN, HB_LOG_TAG, __VA_ARGS__)
#define HB_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, HB_LOG_TAG, __VA_ARGS__)
#else
#include <cstdio>
#define HB_LOGI(...) do { fprintf(stderr, "[HyMt] " __VA_ARGS__); fprintf(stderr, "\n"); } while(0)
#define HB_LOGW(...) do { fprintf(stderr, "[HyMt WARN] " __VA_ARGS__); fprintf(stderr, "\n"); } while(0)
#define HB_LOGE(...) do { fprintf(stderr, "[HyMt ERR] " __VA_ARGS__); fprintf(stderr, "\n"); } while(0)
#endif

#ifdef HB_LINUX_TEST_ABI
// Linux 主机测试：使用与本机编译 libllama.so 匹配的 llama.h 结构定义
#include "llama.h"
#include "ggml.h"
using RawModelParams = llama_model_params;
using RawContextParams = llama_context_params;
using RawBatch = llama_batch;
#else
// Android 官方预编译 libllama.so 的精确 ABI 声明
extern "C" {
typedef int32_t llama_token;
typedef int32_t llama_pos;
typedef int32_t llama_seq_id;
struct llama_model;
struct llama_context;
struct llama_vocab;
struct llama_sampler;

struct RawModelParams {
    alignas(8) uint8_t data[72];
};
struct RawContextParams {
    alignas(8) uint8_t data[136];
};
struct RawBatch {
    int32_t n_tokens;       // +0
    int32_t _pad0;          // +4
    llama_token * token;    // +8
    float * embd;           // +16
    llama_pos * pos;        // +24
    int32_t * n_seq_id;     // +32
    llama_seq_id ** seq_id; // +40
    int8_t * logits;        // +48
};

void ggml_backend_load_all_from_path(const char * path);
void llama_backend_init(void);
void llama_log_set(void (*log_callback)(int, const char *, void *), void * user_data);
RawModelParams llama_model_default_params(void);
RawContextParams llama_context_default_params(void);
struct llama_model * llama_model_load_from_file(const char * model_path, RawModelParams params);
void llama_free_model(struct llama_model * model);
struct llama_context * llama_init_from_model(struct llama_model * model, RawContextParams params);
void llama_free(struct llama_context * ctx);
const struct llama_vocab * llama_model_get_vocab(const struct llama_model * model);
RawBatch llama_batch_init(int32_t n_tokens, int32_t embd, int32_t n_seq_max);
void llama_batch_free(RawBatch batch);
int32_t llama_decode(struct llama_context * ctx, RawBatch batch);
void * llama_get_memory(struct llama_context * ctx);
void llama_memory_clear(void * mem, bool data);
int32_t llama_tokenize(const struct llama_vocab * vocab, const char * text, int32_t text_len,
                       llama_token * tokens, int32_t n_tokens_max, bool add_special, bool parse_special);
int32_t llama_token_to_piece(const struct llama_vocab * vocab, llama_token token, char * buf,
                             int32_t length, int32_t lstrip, bool special);
bool llama_vocab_is_eog(const struct llama_vocab * vocab, llama_token token);
struct RawChainParams { uint32_t v; };
RawChainParams llama_sampler_chain_default_params(void);
struct llama_sampler * llama_sampler_chain_init(RawChainParams params);
void llama_sampler_chain_add(struct llama_sampler * chain, struct llama_sampler * smpl);
struct llama_sampler * llama_sampler_init_top_k(int32_t k);
struct llama_sampler * llama_sampler_init_top_p(float p, size_t min_keep);
struct llama_sampler * llama_sampler_init_temp(float t);
struct llama_sampler * llama_sampler_init_dist(uint32_t seed);
void llama_sampler_reset(struct llama_sampler * smpl);
llama_token llama_sampler_sample(struct llama_sampler * smpl, struct llama_context * ctx, int32_t idx);
void llama_sampler_accept(struct llama_sampler * smpl, llama_token token);
void llama_sampler_free(struct llama_sampler * smpl);
}
#endif

#ifdef HB_LINUX_TEST_ABI
// Linux 分支复用 ggml_backend_load_all_from_path（ggml.h 已声明）
#endif

namespace {

constexpr int BATCH_CAP = 512;
constexpr int MAX_TOKENS_DEFAULT = 512;

std::atomic<bool> g_abort{false};
std::atomic<bool> g_backend_ready{false};

llama_model * g_model = nullptr;
llama_context * g_ctx = nullptr;
const llama_vocab * g_vocab = nullptr;
llama_sampler * g_sampler = nullptr;
RawBatch g_batch{};
bool g_batch_valid = false;

uint32_t g_n_ctx = 2048;
int32_t g_max_tokens = MAX_TOKENS_DEFAULT;
int32_t g_generated_count = 0;
int32_t g_prompt_tokens = 0;
bool g_finished = true;
std::string g_pending_utf8;

double g_prefill_ms = 0.0;
double g_decode_ms = 0.0;
llama_token g_asst_start_token = -1;

#ifdef HB_LINUX_TEST_ABI
using HbLogLevel = ggml_log_level;
#else
using HbLogLevel = int;
#endif

void log_cb(HbLogLevel level, const char * text, void * /*user_data*/) {
#ifdef __ANDROID__
    android_LogPriority prio = ANDROID_LOG_INFO;
    if (level == 4) prio = ANDROID_LOG_ERROR;
    else if (level == 3) prio = ANDROID_LOG_WARN;
    else if (level == 1) prio = ANDROID_LOG_DEBUG;
    __android_log_print(prio, "HyMtLlama", "%s", text ? text : "");
#else
    (void)level;
    fputs(text ? text : "", stderr);
#endif
}

bool abort_cb(void * /*data*/) {
    return g_abort.load(std::memory_order_relaxed);
}

double now_ms() {
    return std::chrono::duration<double, std::milli>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

void cleanup_all() {
    if (g_sampler) {
        llama_sampler_free(g_sampler);
        g_sampler = nullptr;
    }
    if (g_batch_valid) {
        llama_batch_free(g_batch);
        std::memset(&g_batch, 0, sizeof(RawBatch));
        g_batch_valid = false;
    }
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_free_model(g_model);
        g_model = nullptr;
    }
    g_vocab = nullptr;
    g_finished = true;
    g_pending_utf8.clear();
}

int decode_tokens_chunked(const llama_token * tokens, int count, int start_pos, bool want_last_logit) {
    for (int i = 0; i < count; i += BATCH_CAP) {
        const int cur = (count - i) < BATCH_CAP ? (count - i) : BATCH_CAP;
        g_batch.n_tokens = cur;
        for (int j = 0; j < cur; j++) {
            g_batch.token[j] = tokens[i + j];
            g_batch.pos[j] = start_pos + i + j;
            g_batch.n_seq_id[j] = 1;
            g_batch.seq_id[j][0] = 0;
            g_batch.logits[j] = (want_last_logit && j == cur - 1) ? 1 : 0;
        }
        const int rc = llama_decode(g_ctx, g_batch);
        if (rc != 0) {
            if (g_abort.load(std::memory_order_relaxed)) return 1001;
            return rc;
        }
    }
    return 0;
}

std::vector<llama_token> tokenize_text(const std::string & text) {
    if (text.empty()) return {};
    const int n = static_cast<int>(text.size());
    const int need = llama_tokenize(g_vocab, text.data(), n, nullptr, 0, false, true);
    int cap = need < 0 ? -need : (n / 2 + 32);
    if (cap < 64) cap = 64;
    cap += 16;
    std::vector<llama_token> buf(cap);
    const int got = llama_tokenize(g_vocab, text.data(), n, buf.data(), cap, false, true);
    if (got <= 0) return {};
    buf.resize(got);
    return buf;
}

// 计算 g_pending_utf8 开头连续完整 UTF-8 字节的长度（不修改字符串）
size_t complete_prefix_len(const std::string & s) {
    size_t scan = 0;
    const size_t len = s.size();
    while (scan < len) {
        const unsigned char c = static_cast<unsigned char>(s[scan]);
        size_t need = 1;
        if (c < 0x80) need = 1;
        else if ((c & 0xE0) == 0xC0) need = 2;
        else if ((c & 0xF0) == 0xE0) need = 3;
        else if ((c & 0xF8) == 0xF0) need = 4;
        else { scan++; continue; }
        if (scan + need > len) break; // 末尾不完整序列，保留到下个 token
        bool ok = true;
        for (size_t k = 1; k < need; k++) {
            if ((static_cast<unsigned char>(s[scan + k]) & 0xC0) != 0x80) { ok = false; break; }
        }
        if (!ok) { scan++; continue; }
        scan += need;
    }
    return scan;
}

} // namespace

extern "C" {

int hb_core_init(const char * native_lib_dir) {
    if (g_backend_ready.load()) return 0;
    llama_log_set(log_cb, nullptr);
    ggml_backend_load_all_from_path(native_lib_dir ? native_lib_dir : "");
    llama_backend_init();
    g_backend_ready.store(true);
    HB_LOGI("backend initialized, lib dir: %s", native_lib_dir ? native_lib_dir : "");
    return 0;
}

int hb_core_load(const char * model_path, int n_ctx, int n_threads) {
    if (!model_path) return -1;
    cleanup_all();
    if (!g_backend_ready.load()) {
        llama_backend_init();
        g_backend_ready.store(true);
    }
    uint32_t ctx_size = (n_ctx > 0) ? static_cast<uint32_t>(n_ctx) : 2048u;
    int threads = (n_threads > 0) ? n_threads : 4;
    g_n_ctx = ctx_size;

    RawModelParams mp = llama_model_default_params();
    g_model = llama_model_load_from_file(model_path, mp);
    if (!g_model) {
        HB_LOGE("llama_model_load_from_file failed: %s", model_path);
        return -2;
    }

#ifdef HB_LINUX_TEST_ABI
    RawContextParams cp = llama_context_default_params();
    cp.n_ctx = ctx_size;
    cp.n_batch = BATCH_CAP;
    cp.n_ubatch = BATCH_CAP;
    cp.n_seq_max = 1;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = nullptr;
#else
    RawContextParams cp = llama_context_default_params();
    auto put_u32 = [&](int off, uint32_t v) { std::memcpy(cp.data + off, &v, 4); };
    put_u32(0, ctx_size);
    put_u32(4, BATCH_CAP);
    put_u32(8, BATCH_CAP);
    put_u32(12, 1);
    put_u32(16, static_cast<uint32_t>(threads));
    put_u32(20, static_cast<uint32_t>(threads));
    void * cb_ptr = reinterpret_cast<void *>(&abort_cb);
    void * null_p = nullptr;
    std::memcpy(cp.data + 96, &cb_ptr, sizeof(void *));
    std::memcpy(cp.data + 104, &null_p, sizeof(void *));
#endif

    g_ctx = llama_init_from_model(g_model, cp);
    if (!g_ctx) {
        HB_LOGE("llama_init_from_model failed (n_ctx=%u)", ctx_size);
        cleanup_all();
        return -3;
    }

    g_vocab = llama_model_get_vocab(g_model);
    g_batch = llama_batch_init(BATCH_CAP, 0, 1);
    g_batch_valid = true;

    // 采样链必须与官方一致以「终选采样器（dist/greedy）」结尾，否则 llama_sampler_sample 断言 cur_p.selected 失败。
    // top_k(40) + top_p(0.95) + temp(0.3) 与官方 common_sampler_init 默认参数完全对齐，学术翻译稳定干净。
    g_sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(g_sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_top_p(0.95f, 1));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_temp(0.3f));
    llama_sampler_chain_add(g_sampler, llama_sampler_init_dist(12345));

    auto asst_toks = tokenize_text("<｜hy_Assistant｜>");
    if (asst_toks.size() == 1) g_asst_start_token = asst_toks[0];

    g_abort.store(false);
    g_finished = true;
    HB_LOGI("model loaded OK, n_ctx=%u, threads=%d, asst_tok=%d", ctx_size, threads, g_asst_start_token);
    return 0;
}

void hb_core_unload() {
    g_abort.store(true);
    cleanup_all();
}

void hb_core_abort() {
    g_abort.store(true, std::memory_order_relaxed);
}

int hb_core_begin(const char * prompt_utf8, int32_t prompt_len, int32_t max_tokens) {
    if (!g_ctx || !g_model || !g_vocab) return -10;
    g_abort.store(false, std::memory_order_relaxed);
    llama_memory_clear(llama_get_memory(g_ctx), false);
    llama_sampler_reset(g_sampler);
    g_pending_utf8.clear();
    g_generated_count = 0;
    g_prefill_ms = 0.0;
    g_decode_ms = 0.0;

    g_max_tokens = (max_tokens > 0) ? max_tokens : MAX_TOKENS_DEFAULT;
    if (static_cast<uint32_t>(g_max_tokens) > g_n_ctx - 64) {
        g_max_tokens = static_cast<int32_t>(g_n_ctx) - 64;
        if (g_max_tokens < 32) g_max_tokens = 32;
    }

    std::string full = "<｜hy_begin▁of▁sentence｜><｜hy_User｜>";
    if (prompt_utf8 && prompt_len > 0) full.append(prompt_utf8, prompt_utf8 + prompt_len);
    full += "<｜hy_Assistant｜>";

    std::vector<llama_token> toks = tokenize_text(full);
    if (toks.empty()) { g_finished = true; return -11; }

    const uint32_t reserve = static_cast<uint32_t>(g_max_tokens) + 8u;
    const uint32_t max_prompt = (g_n_ctx > reserve) ? (g_n_ctx - reserve) : 64u;
    if (toks.size() > max_prompt) {
        std::vector<llama_token> trimmed;
        size_t keep_head = max_prompt * 6 / 10;
        size_t keep_tail = max_prompt - keep_head - 1;
        trimmed.insert(trimmed.end(), toks.begin(), toks.begin() + keep_head);
        trimmed.insert(trimmed.end(), toks.end() - keep_tail, toks.end());
        if (g_asst_start_token >= 0) trimmed.push_back(g_asst_start_token);
        toks.swap(trimmed);
        HB_LOGW("input truncated to %zu tokens to fit n_ctx=%u", toks.size(), g_n_ctx);
    }

    g_prompt_tokens = static_cast<int32_t>(toks.size());
    double t0 = now_ms();
    int rc = decode_tokens_chunked(toks.data(), (int)toks.size(), 0, true);
    g_prefill_ms = now_ms() - t0;
    if (rc != 0) {
        g_finished = true;
        return rc == 1001 ? 1001 : -12;
    }
    g_finished = false;
    return 0;
}

int hb_core_next_chunk(char * out_buf, int32_t out_buf_len) {
    if (out_buf == nullptr || out_buf_len <= 0) return -1;

    if (g_finished) {
        if (!g_pending_utf8.empty()) {
            size_t n = g_pending_utf8.size() < static_cast<size_t>(out_buf_len)
                ? g_pending_utf8.size() : static_cast<size_t>(out_buf_len);
            std::memcpy(out_buf, g_pending_utf8.data(), n);
            g_pending_utf8.erase(0, n);
            return static_cast<int>(n);
        }
        return -1;
    }

    double t0 = now_ms();
    for (int guard = 0; guard < 32; guard++) {
        if (g_abort.load(std::memory_order_relaxed)) { g_finished = true; break; }
        if (g_generated_count >= g_max_tokens) { g_finished = true; break; }

        llama_token id = llama_sampler_sample(g_sampler, g_ctx, -1);

        if (llama_vocab_is_eog(g_vocab, id)) {
            g_finished = true;
            g_decode_ms += now_ms() - t0;
            if (!g_pending_utf8.empty()) {
                size_t n = g_pending_utf8.size() < static_cast<size_t>(out_buf_len)
                    ? g_pending_utf8.size() : static_cast<size_t>(out_buf_len);
                std::memcpy(out_buf, g_pending_utf8.data(), n);
                g_pending_utf8.erase(0, n);
                return static_cast<int>(n);
            }
            return -1;
        }

        g_batch.n_tokens = 1;
        g_batch.token[0] = id;
        g_batch.pos[0] = static_cast<llama_pos>(g_prompt_tokens + g_generated_count);
        g_batch.n_seq_id[0] = 1;
        g_batch.seq_id[0][0] = 0;
        g_batch.logits[0] = 1;
        if (llama_decode(g_ctx, g_batch) != 0) {
            g_finished = true;
            g_decode_ms += now_ms() - t0;
            return -1;
        }
        g_generated_count++;

        char piece[256];
        int pn = llama_token_to_piece(g_vocab, id, piece, static_cast<int>(sizeof(piece)), 0, false);
        if (pn > 0) g_pending_utf8.append(piece, static_cast<size_t>(pn));

        size_t scan = complete_prefix_len(g_pending_utf8);
        if (scan > 0) {
            size_t copy = scan < static_cast<size_t>(out_buf_len) ? scan : static_cast<size_t>(out_buf_len);
            std::memcpy(out_buf, g_pending_utf8.data(), copy);
            std::string remain;
            if (copy < scan) remain = g_pending_utf8.substr(copy, scan - copy);
            remain += g_pending_utf8.substr(scan);
            g_pending_utf8.swap(remain);
            g_decode_ms += now_ms() - t0;
            return static_cast<int>(copy);
        }
    }
    g_decode_ms += now_ms() - t0;
    return 0;
}

void hb_core_stats(double * out5) {
    if (!out5) return;
    out5[0] = g_prefill_ms;
    out5[1] = g_decode_ms;
    out5[2] = static_cast<double>(g_generated_count);
    out5[3] = static_cast<double>(g_prompt_tokens);
    out5[4] = static_cast<double>(g_n_ctx);
}

} // extern "C"

// ============================================================================
// Android JNI 接口：com.guzifeng.oppowrite.translate.hymt.HymtNativeBridge
// ============================================================================
#ifdef __ANDROID__
extern "C" {

JNIEXPORT jint JNICALL
Java_com_guzifeng_oppowrite_translate_hymt_HymtNativeBridge_nativeInit(JNIEnv *env, jobject, jstring jdir) {
    if (!jdir) return -1;
    const char * dir = env->GetStringUTFChars(jdir, nullptr);
    int rc = hb_core_init(dir);
    env->ReleaseStringUTFChars(jdir, dir);
    return rc;
}

JNIEXPORT jint JNICALL
Java_com_guzifeng_oppowrite_translate_hymt_HymtNativeBridge_nativeLoad(JNIEnv *env, jobject, jstring jpath, jint nCtx, jint nThreads) {
    if (!jpath) return -1;
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    int rc = hb_core_load(path, nCtx, nThreads);
    env->ReleaseStringUTFChars(jpath, path);
    return rc;
}

JNIEXPORT void JNICALL
Java_com_guzifeng_oppowrite_translate_hymt_HymtNativeBridge_nativeUnload(JNIEnv *, jobject) {
    hb_core_unload();
}

JNIEXPORT void JNICALL
Java_com_guzifeng_oppowrite_translate_hymt_HymtNativeBridge_nativeAbort(JNIEnv *, jobject) {
    hb_core_abort();
}

JNIEXPORT jint JNICALL
Java_com_guzifeng_oppowrite_translate_hymt_HymtNativeBridge_nativeBegin(JNIEnv *env, jobject, jbyteArray jprompt, jint maxTokens) {
    if (!jprompt) return -11;
    jsize len = env->GetArrayLength(jprompt);
    std::string bytes;
    bytes.resize(static_cast<size_t>(len));
    if (len > 0) env->GetByteArrayRegion(jprompt, 0, len, reinterpret_cast<jbyte *>(&bytes[0]));
    return hb_core_begin(bytes.data(), static_cast<int32_t>(len), maxTokens);
}

JNIEXPORT jbyteArray JNICALL
Java_com_guzifeng_oppowrite_translate_hymt_HymtNativeBridge_nativeNextChunk(JNIEnv *env, jobject) {
    char buf[512];
    int n = hb_core_next_chunk(buf, static_cast<int32_t>(sizeof(buf)));
    if (n < 0) return nullptr;
    jbyteArray arr = env->NewByteArray(n);
    if (arr && n > 0) env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte *>(buf));
    return arr;
}

JNIEXPORT jdoubleArray JNICALL
Java_com_guzifeng_oppowrite_translate_hymt_HymtNativeBridge_nativeStats(JNIEnv *env, jobject) {
    double st[5] = {0};
    hb_core_stats(st);
    jdoubleArray arr = env->NewDoubleArray(5);
    if (arr) env->SetDoubleArrayRegion(arr, 0, 5, st);
    return arr;
}

} // extern "C"
#endif
