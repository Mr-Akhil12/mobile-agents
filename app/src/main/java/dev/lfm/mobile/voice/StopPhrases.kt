package dev.lfm.mobile.voice

/** Whole utterances that end hands-free mode instead of being sent to the agent. */
object StopPhrases {
    private val STOP = setOf("stop", "stop listening", "stop it", "that's all", "thats all", "that is all", "goodbye", "bye",
        "end", "cancel", "never mind", "nevermind", "quit", "exit", "be quiet")
    fun matches(text: String): Boolean =
        text.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z' ]"), " ").trim().replace(Regex("\\s+"), " ") in STOP
}
