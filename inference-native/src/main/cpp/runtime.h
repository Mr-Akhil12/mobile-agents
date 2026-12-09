#pragma once
#include <atomic>
#include <functional>
#include <mutex>
#include <string>
#include "llama.h"
#include "chat.h"

void initialize_backends();

/** What generate()/warm() is doing, reported to the app as it happens. */
enum class Phase : int { Warming = 0, Reading = 1, Thinking = 2, Responding = 3, CallingTool = 4 };
using ProgressFn = std::function<void(Phase phase, size_t done, size_t total)>;
using TextFn = std::function<void(const std::string &)>;

struct GenerationOptions {
    float temperature = 0.1f;
    int max_tokens = 512;
    int top_k = 50;
    float repeat_penalty = 1.1f;
    bool thinking = false;
};

class Runtime {
public:
    ~Runtime();
    void load(const std::string & path);
    void unload();
    bool supports_thinking();
    void cancel() { cancelled.store(true); }
    std::string generate(const std::string & messages, const std::string & tools,
                         const std::function<void(const std::string &)> & on_content,
                         const GenerationOptions & options = {},
                         const ProgressFn & on_progress = {}, const TextFn & on_reasoning = {});
    /** Prefill the system message + tools ("head") shared by every conversation, so the first turn skips it. */
    void warm(const std::string & messages, const std::string & tools, bool thinking, const ProgressFn & on_progress = {});
    /** Abort an in-flight warm() only; never affects generate(). */
    void stop_warm() { warm_stop.store(true); }
    bool aborting() const { return cancelled.load() || (warming.load() && warm_stop.load()); }
private:
    std::mutex mutex;
    std::atomic<bool> cancelled{false};
    std::atomic<bool> warming{false};
    std::atomic<bool> warm_stop{false};
    llama_model * model = nullptr;
    llama_context * context = nullptr;
    common_chat_templates_ptr templates;
    // Last full prompt (minus its final token) and the shared head. Process-local only, never written to disk.
    std::vector<llama_token> cached_prompt;
    std::vector<uint8_t> cached_state;
    std::vector<llama_token> head_prompt;
    std::vector<uint8_t> head_state;
    void release();
    common_chat_templates_inputs make_input(const std::string & messages, const std::string & tools, bool thinking) const;
    std::vector<llama_token> tokenize(const common_chat_templates_inputs & input) const;
    std::vector<llama_token> head_tokens(const common_chat_templates_inputs & input) const;
    void prefill(std::vector<llama_token> & tokens, size_t from, size_t to, Phase phase = Phase::Reading, const ProgressFn & on_progress = {});
    bool snapshot(std::vector<uint8_t> & state, std::vector<llama_token> & prompt, const std::vector<llama_token> & tokens, size_t n);
};
