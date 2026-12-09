package dev.lfm.mobile.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** One utterance from the user. */
sealed interface Heard {
    data class Text(val text: String) : Heard
    /** Nothing was said before the recognizer gave up. */
    data object Silence : Heard
    data class Failed(val code: Int, val message: String, val needsOfflineLanguage: Boolean = false) : Heard
}

/** Where hands-free mode gets speech from. Validation swaps in a scripted source; the app uses [SpeechInput]. */
interface SpeechSource {
    /** "on-device", "online", or null when nothing can recognize speech on this phone. */
    fun engine(allowOnline: Boolean): String?
    suspend fun listen(allowOnline: Boolean, partial: (String) -> Unit): Heard
}

/**
 * Android's own speech recognizer. It streams partial results and detects end of speech by itself, so hands-free mode
 * needs no model swap. The on-device recognizer keeps audio on the phone. The online one may send audio to the phone's
 * speech provider, so it is used only when the user allows it.
 */
class SpeechInput(private val context: Context) : SpeechSource {
    private val onDevice get() = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    override fun engine(allowOnline: Boolean): String? = when {
        onDevice -> "on-device"
        allowOnline && SpeechRecognizer.isRecognitionAvailable(context) -> "online"
        else -> null
    }

    override suspend fun listen(allowOnline: Boolean, partial: (String) -> Unit): Heard = withContext(Dispatchers.Main) {
        val engine = engine(allowOnline) ?: return@withContext Heard.Failed(-1, "No speech recognition is available on this phone")
        val recognizer = if (engine == "on-device" && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else SpeechRecognizer.createSpeechRecognizer(context)
        try {
            suspendCancellableCoroutine<Heard> { cont ->
                cont.invokeOnCancellation { runCatching { recognizer.cancel() } }
                fun finish(result: Heard) { if (cont.isActive) cont.resume(result) }
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onResults(results: Bundle?) {
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                        finish(if (text.isEmpty()) Heard.Silence else Heard.Text(text))
                    }
                    override fun onPartialResults(results: Bundle?) {
                        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(partial)
                    }
                    override fun onError(error: Int) = finish(when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Heard.Silence
                        else -> Heard.Failed(error, describe(error), needsOfflineLanguage = error == 12 || error == 13)
                    })
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName))
            }
        } finally { recognizer.destroy() }
    }

    companion object {
        fun describe(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Microphone audio error"
            SpeechRecognizer.ERROR_CLIENT -> "Speech recognizer client error"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is missing"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs the network, which is unavailable"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The speech recognizer is busy; try again"
            SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "The speech service failed"
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "Too many speech requests; wait a moment"
            12, 13 -> "Offline speech for your language isn't installed. Install it in Android settings (Google → Voice → Offline speech recognition), or allow online recognition in Controls"
            else -> "Speech recognition error $error"
        }
    }
}
