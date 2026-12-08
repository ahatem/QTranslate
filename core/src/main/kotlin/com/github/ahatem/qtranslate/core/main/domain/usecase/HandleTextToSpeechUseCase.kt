package com.github.ahatem.qtranslate.core.main.domain.usecase

import com.github.ahatem.qtranslate.api.core.Logger
import com.github.ahatem.qtranslate.api.language.LanguageCode
import com.github.ahatem.qtranslate.api.plugin.NotificationType
import com.github.ahatem.qtranslate.api.plugin.SupportedLanguages
import com.github.ahatem.qtranslate.api.tts.TTSAudio
import com.github.ahatem.qtranslate.api.tts.TTSRequest
import com.github.ahatem.qtranslate.api.tts.TextToSpeech
import com.github.ahatem.qtranslate.core.audio.AudioPlayer
import com.github.ahatem.qtranslate.core.main.mvi.MainState
import com.github.ahatem.qtranslate.core.settings.data.ActiveServiceManager
import com.github.ahatem.qtranslate.core.settings.data.Configuration
import com.github.ahatem.qtranslate.core.settings.data.ExtraOutputSource
import com.github.ahatem.qtranslate.core.settings.data.TextSource
import com.github.ahatem.qtranslate.core.shared.AppConstants
import com.github.ahatem.qtranslate.core.shared.StatusCode
import com.github.ahatem.qtranslate.api.plugin.ServiceRole
import com.github.ahatem.qtranslate.core.shared.logging.LoggerFactory
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.onOk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.github.ahatem.qtranslate.core.shared.util.shortSummary

class HandleTextToSpeechUseCase(
    private val activeServiceManager: ActiveServiceManager,
    private val settingsState: StateFlow<Configuration>,
    private val audioPlayer: AudioPlayer,
    loggerFactory: LoggerFactory
) {
    private val logger: Logger = loggerFactory.getLogger("HandleTextToSpeechUseCase")

    /** Mirrors [AudioPlayer.isPlaying] — collected by [com.github.ahatem.qtranslate.core.main.mvi.MainStore]
     *  to drive the listen/stop button toggle in the UI. */
    val isPlaying: StateFlow<Boolean> = audioPlayer.isPlaying

    /**
     * Stops any audio currently playing. No-op if nothing is playing.
     * Called when the user clicks the Stop button or dispatches [com.github.ahatem.qtranslate.core.main.mvi.MainIntent.StopTTS].
     */
    fun stop() {
        logger.info("TTS stopped by user")
        audioPlayer.stop()
    }

    suspend operator fun invoke(
        currentState: MainState,
        textSource: TextSource,
        textOverride: String?,
        languageOverride: LanguageCode? = null,
        onStatusUpdate: suspend (code: StatusCode, type: NotificationType, isTemporary: Boolean) -> Unit,
        requestStillCurrent: () -> Boolean = { true }
    ) {
        if (!requestStillCurrent()) return
        val textToSynthesize = textOverride ?: getTextFromSource(currentState, textSource)
        // Omitted means derive from the requested panel. Explicit AUTO means the external
        // text's language is unknown; borrowing an unrelated panel detection would invent
        // provenance (notably for OCR results whose provider reports no language).
        val language = if (languageOverride == null) determineLanguage(currentState, textSource)
            else languageOverride.takeIf { it != LanguageCode.AUTO }

        if (textToSynthesize.isBlank()) {
            logger.debug("TTS skipped: text is blank")
            onStatusUpdate(StatusCode.NoTextToSpeak, NotificationType.WARNING, true)
            return
        }

        if (language == null) {
            logger.warn("Cannot determine language for TTS")
            onStatusUpdate(StatusCode.CannotDetermineLanguage, NotificationType.WARNING, true)
            return
        }

        val ttsService = activeServiceManager.getActiveService<TextToSpeech>(ServiceRole.TTS)
        if (ttsService == null) {
            logger.warn("No TTS service available")
            onStatusUpdate(StatusCode.NoTtsServiceActive, NotificationType.WARNING, true)
            return
        }

        val languageSupported = when (val supported = ttsService.supportedLanguages) {
            is SupportedLanguages.All -> true
            is SupportedLanguages.Dynamic -> true
            is SupportedLanguages.Specific -> language in supported.languages
        }

        if (!languageSupported) {
            logger.warn("TTS service '${ttsService.name}' does not support language: $language")
            onStatusUpdate(StatusCode.TtsLanguageNotSupported(ttsService.name), NotificationType.WARNING, true)
            return
        }

        logger.info("Starting TTS with '${ttsService.name}' for $textSource, language: $language")
        onStatusUpdate(StatusCode.ConvertingToSpeech, NotificationType.INFO, false)

        val request = TTSRequest.ByLanguage(text = textToSynthesize, language = language)

        val result = withTimeoutOrNull(AppConstants.TTS_TIMEOUT_MS) {
            ttsService.synthesize(request)
        }

        if (result == null) {
            logger.error("TTS timed out after ${AppConstants.TTS_TIMEOUT_MS}ms")
            onStatusUpdate(StatusCode.TtsTimeout, NotificationType.ERROR, true)
            return
        }

        result
            .onOk { response ->
                if (!requestStillCurrent()) {
                    logger.debug("TTS result discarded because its request is no longer current")
                    return@onOk
                }
                when (val audio = response.audio) {
                    is TTSAudio.Bytes -> {
                        logger.info("TTS successful — playing ${audio.data.size} bytes (${audio.format})")
                        onStatusUpdate(StatusCode.PlayingAudio, NotificationType.INFO, false)
                        audioPlayer.play(audio)
                        onStatusUpdate(StatusCode.AudioPlaybackComplete, NotificationType.SUCCESS, true)
                    }

                    is TTSAudio.StreamUrl -> {
                        if (!requestStillCurrent()) return@onOk
                        logger.info("TTS returned stream URL — downloading audio")
                        onStatusUpdate(StatusCode.DownloadingAudio, NotificationType.INFO, false)

                        val bytes: ByteArray? = withContext(Dispatchers.IO) {
                            try {
                                // Bounded like the request that produced the URL: a stalled
                                // stream otherwise held "Downloading audio" with no end.
                                val connection = java.net.URI(audio.url).toURL().openConnection().apply {
                                    connectTimeout = AppConstants.TTS_TIMEOUT_MS.toInt()
                                    readTimeout = AppConstants.TTS_TIMEOUT_MS.toInt()
                                }
                                connection.getInputStream().use { it.readBytes() }
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (e: Exception) {
                                null
                            }
                        }

                        if (!requestStillCurrent()) return@onOk
                        if (bytes == null || bytes.isEmpty()) {
                            logger.error("Audio stream download failed")
                            onStatusUpdate(StatusCode.AudioDownloadFailed, NotificationType.ERROR, true)
                        } else {
                            logger.info("Stream downloaded — playing ${bytes.size} bytes (${audio.format})")
                            onStatusUpdate(StatusCode.PlayingAudio, NotificationType.INFO, false)
                            audioPlayer.play(TTSAudio.Bytes(bytes, audio.format))
                            onStatusUpdate(StatusCode.AudioPlaybackComplete, NotificationType.SUCCESS, true)
                        }
                    }
                }
            }
            .onErr { error ->
                logger.error("TTS failed: ${error::class.simpleName}")
                val summary = error.shortSummary()
                onStatusUpdate(StatusCode.TtsFailed(summary), NotificationType.ERROR, true)
            }
    }

    private fun getTextFromSource(state: MainState, source: TextSource): String =
        when (source) {
            TextSource.Input -> state.inputText
            TextSource.Output -> state.translatedText
            TextSource.ExtraOutput -> state.extraOutputText
        }

    private fun determineLanguage(state: MainState, source: TextSource): LanguageCode? =
        when (source) {
            TextSource.Input -> if (state.sourceLanguage == LanguageCode.AUTO) state.detectedSourceLanguage else state.sourceLanguage
            TextSource.Output -> state.targetLanguage
            TextSource.ExtraOutput -> when (settingsState.value.extraOutputSource) {
                ExtraOutputSource.Input -> if (state.sourceLanguage == LanguageCode.AUTO) state.detectedSourceLanguage else state.sourceLanguage
                ExtraOutputSource.Output -> state.targetLanguage
            }
        }

    fun shutdown() {
        logger.info("Shutting down TTS use case")
        runCatching { audioPlayer.close() }.onFailure { e ->
            logger.error("Error closing audio player during shutdown: ${e::class.simpleName}")
        }
    }
}
