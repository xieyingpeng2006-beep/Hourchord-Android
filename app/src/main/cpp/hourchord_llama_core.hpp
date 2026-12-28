// 平台无关的 C++17 推理核心：使用 llama_batch_ext_* 与 llama_process，零弃用 API、零日志、零原文落盘。
#pragma once

#include "llama.h"
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace hc_infer {

constexpr int CAP = 2048;
constexpr int BATCH = 256;
constexpr int BLOCK = 768;
constexpr int MAX_LIMIT = 180;
constexpr size_t EXPECTED_PREFIX_TOKENS = 952;
constexpr size_t MAX_SNAPSHOT_BYTES = 256u * 1024u * 1024u;
constexpr size_t MAX_OUTPUT_BYTES = 32768u;

// 单字节错误码不含任何部分输出文本；成功包前缀为 [actual_mode, prefix_cached]。
enum class Limit : uint8_t { Input = 2, Output = 3 };

using Model = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;
using BatchExt = std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)>;
using Sampler = std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)>;

inline std::mutex execution;
inline std::atomic_bool cancelled{false};
inline std::atomic_int actual{-1};
inline bool initialized = false;
inline int input_tokens = 0;
inline int sampled_tokens = 0;
inline Model model(nullptr, llama_model_free);
inline std::vector<llama_token> prefix;
inline std::vector<uint8_t> snapshot;

inline bool stop(void *) { return cancelled.load(); }
inline bool progress(float, void *) { return !stop(nullptr); }
inline void check(bool valid) {
    if (!valid || cancelled.load()) {
        throw 1;
    }
}

inline void reset_runtime() {
    std::vector<uint8_t>().swap(snapshot);
    std::vector<llama_token>().swap(prefix);
    model.reset();
    if (initialized) {
        llama_backend_free();
    }
    initialized = false;
}

inline std::vector<llama_token> tokenize(const std::string & text, int max_tokens, bool count = false) {
    check(bool(model));
    check(max_tokens >= 1 && max_tokens <= MAX_LIMIT);
    std::vector<llama_token> v(CAP);
    const int n = llama_tokenize(
        llama_model_get_vocab(model.get()),
        text.data(),
        static_cast<int32_t>(text.size()),
        v.data(),
        CAP,
        true,
        true
    );
    // llama_tokenize 缓冲区不足时返回所需 token 数的负数。
    check(n != INT32_MIN && n != 0);
    if (count) {
        input_tokens = n < 0 ? -n : n;
    }
    if (n < 0 || n > CAP - max_tokens) {
        throw Limit::Input;
    }
    v.resize(static_cast<size_t>(n));
    return v;
}

inline Context make_context(int threads) {
    check(threads >= 1 && threads <= 4);
    auto params = llama_context_default_params();
    params.n_ctx = CAP;
    params.n_batch = params.n_ubatch = BATCH;
    params.n_threads = params.n_threads_batch = threads;
    params.n_seq_max = 1;
    params.abort_callback = stop;
    Context ctx(llama_init_from_model(model.get(), params), llama_free);
    check(bool(ctx));
    return ctx;
}

inline void feed_chunk(
    llama_context * ctx,
    llama_batch_ext * batch,
    const llama_token * tokens,
    int count,
    llama_pos start_pos
) {
    check(count > 0);
    llama_batch_ext_clear(batch);
    for (int i = 0; i < count; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
        check(idx == i);
        const llama_pos p = start_pos + i;
        check(llama_batch_ext_set_pos(batch, idx, &p));
        check(llama_batch_ext_set_output_logits(batch, idx, i == count - 1));
    }
    check(llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch) == 0);
}

inline void feed(llama_context * ctx, llama_batch_ext * batch, const std::vector<llama_token> & v, int pos, int end) {
    while (pos < end) {
        const int n = std::min(BATCH - pos % BATCH, end - pos);
        feed_chunk(ctx, batch, v.data() + pos, n, static_cast<llama_pos>(pos));
        pos += n;
    }
    llama_synchronize(ctx);
}

inline void prime(int threads) {
    auto ctx = make_context(threads);
    BatchExt batch(llama_batch_ext_init(ctx.get()), llama_batch_ext_free);
    check(bool(batch));
    feed(ctx.get(), batch.get(), prefix, 0, BLOCK);
    const size_t cap = llama_state_get_size(ctx.get());
    check(cap > 0 && cap < MAX_SNAPSHOT_BYTES);
    snapshot.resize(cap);
    const size_t n = llama_state_get_data(ctx.get(), snapshot.data(), cap);
    check(n > 0 && n <= cap);
    snapshot.resize(n);
}

inline std::string generate(
    const std::string & text,
    const std::string & grammar,
    int threads,
    int max_tokens,
    int actual_mode
) {
    check(threads >= 1 && threads <= 4);
    check(max_tokens >= 1 && max_tokens <= MAX_LIMIT);
    auto ids = tokenize(text, max_tokens, true);
    const bool match = ids.size() > prefix.size() && std::equal(prefix.begin(), prefix.end(), ids.begin());
    if (match && snapshot.empty()) {
        prime(threads);
    }
    auto ctx = make_context(threads);
    BatchExt batch(llama_batch_ext_init(ctx.get()), llama_batch_ext_free);
    check(bool(batch));
    const auto * vocab = llama_model_get_vocab(model.get());
    Sampler chain(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    check(bool(chain));
    auto * g = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
    check(g != nullptr);
    llama_sampler_chain_add(chain.get(), g);
    llama_sampler_chain_add(chain.get(), llama_sampler_init_greedy());
    if (match) {
        check(llama_state_set_data(ctx.get(), snapshot.data(), snapshot.size()) == snapshot.size());
    }
    feed(ctx.get(), batch.get(), ids, match ? BLOCK : 0, static_cast<int>(ids.size()));

    std::string out;
    for (int i = 0; i < max_tokens; ++i) {
        check(llama_get_logits_ith(ctx.get(), -1) != nullptr);
        const auto next = llama_sampler_sample(chain.get(), ctx.get(), -1);
        check(next >= 0 && next < llama_vocab_n_tokens(vocab));
        sampled_tokens = i + 1;
        if (llama_vocab_is_eog(vocab, next)) {
            check(!out.empty() && out.find('\0') == std::string::npos);
            return std::string{static_cast<char>(actual_mode), static_cast<char>(match)} + out;
        }
        char piece[1024];
        const int n = llama_token_to_piece(vocab, next, piece, sizeof(piece), 0, false);
        check(n >= 0 && out.size() + static_cast<size_t>(n) <= MAX_OUTPUT_BYTES);
        out.append(piece, static_cast<size_t>(n));
        if (i + 1 == max_tokens) {
            throw Limit::Output;
        }
        feed_chunk(ctx.get(), batch.get(), &next, 1, static_cast<llama_pos>(ids.size()) + i);
    }
    throw 1;
}

}  // namespace hc_infer
