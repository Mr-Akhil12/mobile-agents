package dev.lfm.nativebridge

/** All operations except cancel are serialized on the app inference dispatcher. */
object NativeInference {
    init { System.loadLibrary("lfm_jni") }
    fun interface Listener { fun onContent(content: String) }
    /** Live progress. Phases: 0 warming (one-time prefill of instructions), 1 reading the prompt (done/total tokens),
     *  2 thinking, 3 responding, 4 writing a tool call (done = tokens generated, total = token budget). */
    interface ProgressListener { fun onProgress(phase: Int, done: Int, total: Int); fun onReasoning(text: String) }
    external fun load(path: String)
    fun generate(messagesJson: String, toolsJson: String, listener: Listener): String =
        generateConfigured(messagesJson, toolsJson, "{}", listener)
    fun generateConfigured(messagesJson: String, toolsJson: String, settingsJson: String, listener: Listener): String =
        generateWithProgress(messagesJson, toolsJson, settingsJson, listener, null)
    external fun generateWithProgress(messagesJson: String, toolsJson: String, settingsJson: String, listener: Listener, progress: ProgressListener?): String
    external fun supportsThinking(): Boolean
    external fun cancel()
    /** Prefill the shared system message + tools so a new conversation's first turn reuses it. */
    fun warm(messagesJson: String, toolsJson: String, thinking: Boolean) = warmWithProgress(messagesJson, toolsJson, thinking, null)
    external fun warmWithProgress(messagesJson: String, toolsJson: String, thinking: Boolean, progress: ProgressListener?)
    /** Abort a running warm() (like cancel, callable from any thread); never affects generation. */
    external fun stopWarm()
    external fun unload()
}
