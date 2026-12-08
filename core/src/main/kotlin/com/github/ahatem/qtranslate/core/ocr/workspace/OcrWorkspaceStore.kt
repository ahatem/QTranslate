package com.github.ahatem.qtranslate.core.ocr.workspace

import com.github.ahatem.qtranslate.api.language.LanguageCode
import com.github.ahatem.qtranslate.api.ocr.ImageData
import com.github.ahatem.qtranslate.api.ocr.OCRTextRegion
import com.github.ahatem.qtranslate.api.plugin.ServiceError
import com.github.ahatem.qtranslate.core.ocr.OcrExtractionOutcome
import com.github.ahatem.qtranslate.core.ocr.OcrExtractionUseCase
import com.github.ahatem.qtranslate.core.ocr.OcrProviderInfo
import com.github.ahatem.qtranslate.core.ocr.OcrServiceCatalog
import com.github.ahatem.qtranslate.core.ocr.preprocessOcrText
import com.github.ahatem.qtranslate.core.ocr.resolveOcrLanguage
import com.github.ahatem.qtranslate.core.settings.data.Configuration
import com.github.ahatem.qtranslate.core.settings.data.OcrSettings
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.fold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A typed workspace failure the UI can localize without showing provider bodies. */
sealed interface OcrWorkspaceError {
    data object NoImage : OcrWorkspaceError
    data object NoProvider : OcrWorkspaceError
    data object NoText : OcrWorkspaceError
    data object Timeout : OcrWorkspaceError
    data object ImageOpenFailed : OcrWorkspaceError
    data object ClipboardEmpty : OcrWorkspaceError
    data class Failed(val summary: String) : OcrWorkspaceError
}

/** The workspace error for an extraction outcome, or null when it recognized text. */
fun OcrExtractionOutcome.workspaceError(): OcrWorkspaceError? = when (this) {
    is OcrExtractionOutcome.Success -> null
    OcrExtractionOutcome.NoText -> OcrWorkspaceError.NoText
    OcrExtractionOutcome.Timeout -> OcrWorkspaceError.Timeout
    OcrExtractionOutcome.NoService -> OcrWorkspaceError.NoProvider
    is OcrExtractionOutcome.Failure -> OcrWorkspaceError.Failed(summary)
}

/**
 * Translates the workspace's text. The workspace keeps its own translation instead of borrowing
 * the main window's, so recognizing and correcting a capture never rewrites the main input, its
 * languages or its history. "Open in main window" is the explicit hand-over.
 */
fun interface OcrWorkspaceTranslator {
    suspend fun translate(text: String, source: LanguageCode, target: LanguageCode): Result<String, ServiceError>
}

/** Everything the OCR Workspace renders. */
data class OcrWorkspaceState(
    val image: ImageData? = null,
    val imageLabel: String = "",
    val providers: List<OcrProviderInfo> = emptyList(),
    val providerId: String? = null,
    val languages: List<LanguageCode> = emptyList(),
    /** The language requested for the next recognition run. */
    val language: LanguageCode = LanguageCode.AUTO,
    /**
     * The language that belongs to [recognizedText] itself, from the provider's detection or
     * the explicit language that request used. Never rewritten by changing [language].
     */
    val recognizedLanguage: LanguageCode? = null,
    val recognizedText: String = "",
    val isEdited: Boolean = false,
    val isRecognizing: Boolean = false,
    /** A new image input has been claimed and its bytes are still being materialized. */
    val isLoadingImage: Boolean = false,
    val error: OcrWorkspaceError? = null,
    val regions: List<OCRTextRegion> = emptyList(),
    val showAnnotations: Boolean = false,
    /** Translation From. AUTO lets the translator detect it, helped by [recognizedLanguage]. */
    val translationSource: LanguageCode = LanguageCode.AUTO,
    val translationTarget: LanguageCode = LanguageCode.ENGLISH,
    /** The translation of [recognizedText], or empty when there is none yet. */
    val translatedText: String = "",
    val isTranslating: Boolean = false,
    val translationFailed: Boolean = false,
    /**
     * The engine or recognition language changed while [recognizedText] had edits. Recognizing
     * again would replace them, so the workspace offers it instead of doing it.
     */
    val recognizeAgainOffered: Boolean = false,
) {
    val hasImage: Boolean get() = image != null
    val hasText: Boolean get() = recognizedText.isNotBlank()
    /** No OCR service is usable, so recognition cannot run until one is set up. */
    val needsProvider: Boolean get() = providerId == null
    val canRunOcr: Boolean get() = image != null && providerId != null && !isRecognizing && !isLoadingImage
    val canTranslate: Boolean get() = hasText && !isRecognizing && !isLoadingImage

    /** The source sent to the translator: the chosen From, or the recognized language for Auto. */
    val effectiveTranslationSource: LanguageCode
        get() = if (translationSource == LanguageCode.AUTO) recognizedLanguage ?: LanguageCode.AUTO else translationSource
}

/**
 * Owns the OCR Workspace: the current image, provider/language choice, the recognized/edited
 * text and its translation, with at most one recognition and one translation in flight.
 *
 * Recognition runs when an image arrives and again when the engine or recognition language
 * changes, unless the text has edits; then it waits for an explicit re-run. Translation follows
 * the text: right after recognition, and [translationDebounceMillis] after the last edit.
 *
 * ### Ownership
 * Image-input ownership and OCR-request ownership move under one lock. Every state publication
 * checks that ownership *inside* the same lock that commits it, so a superseded request cannot
 * publish after a newer one has taken over. The lock never spans provider I/O or coroutine
 * starts; those are detached and cancelled/started afterwards.
 */
class OcrWorkspaceStore(
    private val scope: CoroutineScope,
    private val extraction: OcrExtractionUseCase,
    private val catalog: OcrServiceCatalog,
    private val configuration: () -> Configuration,
    private val ocrSettings: () -> OcrSettings = { configuration().ocr },
    private val translationSource: () -> LanguageCode = { LanguageCode.AUTO },
    private val translator: OcrWorkspaceTranslator = OcrWorkspaceTranslator { _, _, _ ->
        Err(ServiceError.ConfigurationError("No translation service is active."))
    },
    translationTarget: LanguageCode = LanguageCode.ENGLISH,
    private val translationDebounceMillis: Long = 600L,
) {
    private val _state = MutableStateFlow(
        OcrWorkspaceState(
            showAnnotations = ocrSettings().showWorkspaceAnnotations,
            translationSource = translationSource(),
            translationTarget = translationTarget,
        )
    )
    val state: StateFlow<OcrWorkspaceState> = _state.asStateFlow()

    private val lock = Any()
    private var generation: Long = 0L
    private var inputGeneration: Long = 0L
    private var ocrJob: Job? = null
    private var translationGeneration: Long = 0L

    /** The text was edited after the running recognition started, so its result must not replace it. */
    private var editedDuringRecognition: Boolean = false
    private var translationJob: Job? = null
    private var closed: Boolean = false

    /** Last successfully displayed input, restored when a new materialization fails. */
    private var lastGoodState: OcrWorkspaceState? = null

    /**
     * Whether the current language came from an explicit user choice. Catalog refreshes and
     * dynamic language lists must not overwrite that, while the initial adoption of a saved
     * recognition language must still happen after a dynamic provider's list arrives.
     */
    private var languageChosenByUser: Boolean = false

    /**
     * Test seams around the publication attempt. Production leaves both null. A deterministic
     * race test can hold one request exactly where an implementation without the ownership lock
     * would be about to commit, then let a newer request own the store.
     */
    internal var beforePublication: ((token: Long) -> Unit)? = null
    internal var afterPublication: ((token: Long) -> Unit)? = null

    private data class StartedOcr(val previousJob: Job?, val job: Job)

    /** Work claimed under the lock, cancelled and started only after it is released. */
    private class Launch(private val previous: Job?, private val job: Job?) {
        fun go() {
            previous?.cancel()
            job?.start()
        }
    }

    init {
        // The catalog is shared and eagerly populated. Adopt its current value synchronously so
        // an image opened immediately after construction already has a provider to recognize with.
        applyProviders(catalog.providers.value)
        scope.launch {
            catalog.providers.collect { providers ->
                applyProviders(providers)
            }
        }
    }

    /**
     * Applies catalog changes without letting an in-flight request from the old provider publish
     * under the new provider's label. A changed provider or language is a new recognition context.
     */
    private fun applyProviders(providers: List<OcrProviderInfo>) {
        var previous: Job? = null
        synchronized(lock) {
            if (closed) return
            val before = _state.value
            val next = before.withProviders(providers).let {
                // A provider becoming available resolves the "no provider" failure.
                if (it.providerId != null && it.error == OcrWorkspaceError.NoProvider) it.copy(error = null) else it
            }
            val contextChanged = next.providerId != before.providerId || next.language != before.language
            // A dynamic provider starts with an empty language list and fills it asynchronously.
            // That metadata arrival is not a user-initiated context change: the in-flight request
            // was sent with AUTO and the provider resolves it. Cancelling here made the first
            // workspace auto-run disappear with no error.
            val metadataOnly = before.providerId == next.providerId &&
                before.languages.isEmpty() &&
                next.languages.isNotEmpty()
            if (contextChanged && before.isRecognizing && !metadataOnly) {
                previous = invalidateLocked()
                _state.value = next.copy(isRecognizing = false, error = null)
            } else {
                _state.value = next
            }
        }
        previous?.cancel()
    }

    /**
     * Claims a new image input synchronously, before any decoding or encoding starts.
     *
     * Every pending operation that belonged to the previous image is invalidated here, so the
     * newest input owns the workspace from the moment the user asks for it.
     */
    fun beginImageInput(): Long? {
        var previous: Job? = null
        var previousTranslation: Job? = null
        val token = synchronized(lock) {
            if (closed) return null
            val next = ++inputGeneration
            previous = invalidateLocked()
            previousTranslation = invalidateTranslationLocked()
            val current = _state.value
            if (!current.isLoadingImage && (current.image != null || current.hasText)) {
                lastGoodState = current
            }
            _state.value = current.copy(
                image = null,
                imageLabel = "",
                recognizedText = "",
                recognizedLanguage = null,
                isEdited = false,
                regions = emptyList(),
                error = null,
                isRecognizing = false,
                isLoadingImage = true,
                translatedText = "",
                isTranslating = false,
                translationFailed = false,
                recognizeAgainOffered = false,
            )
            next
        }
        previous?.cancel()
        previousTranslation?.cancel()
        return token
    }

    /**
     * Publishes materialized bytes for [token], or refuses when a newer input already owns the
     * workspace. The optional auto-run starts under the same ownership gate, so it cannot run
     * against a later image.
     */
    fun completeImageInput(
        token: Long,
        image: ImageData,
        label: String,
        autoRun: Boolean,
        initialText: String? = null,
        initialRegions: List<OCRTextRegion> = emptyList(),
        recognizedLanguage: LanguageCode? = null,
        /**
         * A recognition error the caller already met with this image. It is shown instead of
         * running recognition again with the same engine and language.
         */
        initialError: OcrWorkspaceError? = null,
    ): Boolean {
        var started: StartedOcr? = null
        var translation: Launch? = null
        synchronized(lock) {
            if (closed || token != inputGeneration) return false
            val current = _state.value
            val next = current.copy(
                image = image,
                imageLabel = label,
                recognizedText = initialText.orEmpty(),
                recognizedLanguage = if (initialText != null) recognizedLanguage else null,
                isEdited = false,
                regions = if (initialText != null) initialRegions else emptyList(),
                error = initialError,
                isRecognizing = false,
                isLoadingImage = false,
            )
            _state.value = next
            lastGoodState = next
            if (autoRun && initialText == null && initialError == null) {
                if (next.providerId == null) {
                    // Without a provider the auto-run cannot start. Say so instead of leaving a
                    // fresh image beside a disabled Recognize button and a "Ready" status.
                    _state.value = next.copy(error = OcrWorkspaceError.NoProvider)
                } else {
                    started = startOcrLocked(next)
                }
            }
            // Text handed over from a capture is translated straight away, like a fresh result.
            if (initialText != null) translation = scheduleTranslationLocked(delayMillis = 0L)
        }
        started?.previousJob?.cancel()
        started?.job?.start()
        translation?.go()
        return true
    }

    /** Publishes a typed failure only while [token] still owns the image input. */
    fun failImageInput(token: Long, error: OcrWorkspaceError): Boolean {
        synchronized(lock) {
            if (closed || token != inputGeneration) return false
            val fallback = lastGoodState
            _state.update { current ->
                if (fallback != null) {
                    current.copy(
                        image = fallback.image,
                        imageLabel = fallback.imageLabel,
                        recognizedText = fallback.recognizedText,
                        recognizedLanguage = fallback.recognizedLanguage,
                        isEdited = fallback.isEdited,
                        regions = fallback.regions,
                        isRecognizing = false,
                        isLoadingImage = false,
                        error = error,
                        translatedText = fallback.translatedText,
                        translationFailed = fallback.translationFailed,
                    )
                } else {
                    current.copy(
                        image = null,
                        imageLabel = "",
                        recognizedText = "",
                        recognizedLanguage = null,
                        regions = emptyList(),
                        isRecognizing = false,
                        isLoadingImage = false,
                        error = error,
                    )
                }
            }
            return true
        }
    }

    fun isImageInputCurrent(token: Long): Boolean = synchronized(lock) {
        !closed && token == inputGeneration
    }

    /** Convenience for callers that already hold materialized bytes. */
    fun openImage(image: ImageData, label: String, autoRun: Boolean = true) {
        val token = beginImageInput() ?: return
        completeImageInput(token, image, label, autoRun)
    }

    /**
     * Adopts an OCR result the capture workflow already produced. This is used when the
     * configured destination opens the workspace: running recognition a second time would be
     * both slower and a different result than the one the workflow acted on.
     */
    fun openWithResult(
        image: ImageData,
        label: String,
        text: String,
        regions: List<OCRTextRegion>,
        recognizedLanguage: LanguageCode? = null,
    ) {
        val token = beginImageInput() ?: return
        completeImageInput(
            token = token,
            image = image,
            label = label,
            autoRun = false,
            initialText = text,
            initialRegions = regions,
            recognizedLanguage = recognizedLanguage,
        )
    }

    /**
     * Switches the OCR engine. The image is recognized again with it, unless the text has edits:
     * then [OcrWorkspaceState.recognizeAgainOffered] asks first.
     */
    fun selectProvider(providerId: String?) {
        var previous: Job? = null
        var started: StartedOcr? = null
        synchronized(lock) {
            if (closed) return
            if (providerId != null && providerId == _state.value.providerId) return
            val provider = _state.value.providers.firstOrNull { it.id == providerId }
            previous = invalidateLocked()
            languageChosenByUser = false
            _state.update { current ->
                current.copy(
                    providerId = provider?.id,
                    languages = provider?.languages.orEmpty(),
                    language = defaultLanguage(provider),
                    isRecognizing = false,
                    error = null,
                )
            }
            started = rerunOrOfferLocked()
        }
        previous?.cancel()
        started?.previousJob?.cancel()
        started?.job?.start()
    }

    /** Changes the recognition language and, like [selectProvider], recognizes again or offers to. */
    fun selectLanguage(language: LanguageCode) {
        var started: StartedOcr? = null
        synchronized(lock) {
            if (closed) return
            val unchanged = language == _state.value.language
            languageChosenByUser = true
            if (unchanged) return
            _state.update { it.copy(language = language) }
            started = rerunOrOfferLocked()
        }
        started?.previousJob?.cancel()
        started?.job?.start()
    }

    private fun rerunOrOfferLocked(): StartedOcr? {
        val snapshot = _state.value
        if (snapshot.image == null || snapshot.isLoadingImage || snapshot.providerId == null) return null
        if (snapshot.isEdited) {
            _state.value = snapshot.copy(recognizeAgainOffered = true)
            return null
        }
        return startOcrLocked(snapshot)
    }

    /** Sets the translation From and translates again. */
    fun selectTranslationSource(language: LanguageCode) = changeTranslation { it.copy(translationSource = language) }

    /** Sets the translation To and translates again. */
    fun selectTranslationTarget(language: LanguageCode) = changeTranslation { it.copy(translationTarget = language) }

    /**
     * Exchanges From and To. With From on Auto, the recognized language takes To's place; with
     * no recognized language there is nothing to swap to, so nothing changes.
     */
    fun swapTranslationLanguages() = changeTranslation { current ->
        val newTarget = if (current.translationSource == LanguageCode.AUTO) {
            current.recognizedLanguage ?: return@changeTranslation current
        } else {
            current.translationSource
        }
        current.copy(translationSource = current.translationTarget, translationTarget = newTarget)
    }

    /** Translates the current text now, skipping the pause after editing. */
    fun translateNow() = changeTranslation { it }

    /** Stops the translation in flight, or the one waiting for typing to pause. The text stays. */
    fun cancelTranslation() {
        val previous = synchronized(lock) {
            if (closed) return
            _state.update { it.copy(isTranslating = false) }
            invalidateTranslationLocked()
        }
        previous?.cancel()
    }

    private fun changeTranslation(change: (OcrWorkspaceState) -> OcrWorkspaceState) {
        val launch = synchronized(lock) {
            if (closed) return
            _state.value = change(_state.value)
            scheduleTranslationLocked(delayMillis = 0L)
        }
        launch.go()
    }

    fun runOcr() {
        var started: StartedOcr? = null
        synchronized(lock) {
            if (closed) return
            val snapshot = _state.value
            if (snapshot.isLoadingImage) return
            if (snapshot.image == null) {
                _state.value = snapshot.copy(error = OcrWorkspaceError.NoImage)
                return
            }
            if (snapshot.providerId == null) {
                _state.value = snapshot.copy(error = OcrWorkspaceError.NoProvider)
                return
            }
            started = startOcrLocked(snapshot)
        }
        started?.previousJob?.cancel()
        started?.job?.start()
    }

    fun cancelOcr() {
        var previous: Job? = null
        synchronized(lock) {
            if (closed) return
            previous = invalidateLocked()
            _state.update { it.copy(isRecognizing = false) }
        }
        previous?.cancel()
    }

    fun updateText(text: String) {
        val launch = synchronized(lock) {
            if (closed) return
            if (text == _state.value.recognizedText) return
            // Editing changes the text, not the language it was recognized in.
            if (_state.value.isRecognizing) editedDuringRecognition = true
            _state.update { it.copy(recognizedText = text, isEdited = true) }
            // Loading edits are temporary. They cannot redefine the successfully materialized
            // image/result that failure recovery must restore.
            if (!_state.value.isLoadingImage) lastGoodState = _state.value
            // Translate once typing pauses, not on every keystroke.
            scheduleTranslationLocked(delayMillis = translationDebounceMillis)
        }
        launch.go()
    }

    fun toggleAnnotations() {
        synchronized(lock) {
            if (closed) return
            _state.update { it.copy(showAnnotations = !it.showAnnotations) }
        }
    }

    /** Cancels owned work and permanently stops this store from mutating state. */
    fun close() {
        var previous: Job? = null
        var previousTranslation: Job? = null
        synchronized(lock) {
            if (closed) return
            closed = true
            generation += 1
            previous = ocrJob
            ocrJob = null
            previousTranslation = invalidateTranslationLocked()
            _state.update { it.copy(isRecognizing = false, isTranslating = false) }
        }
        previous?.cancel()
        previousTranslation?.cancel()
    }

    private fun invalidateLocked(): Job? {
        generation += 1
        val previous = ocrJob
        ocrJob = null
        return previous
    }

    private fun invalidateTranslationLocked(): Job? {
        translationGeneration += 1
        val previous = translationJob
        translationJob = null
        return previous
    }

    /**
     * Supersedes any translation in flight and schedules one for the text as it is after
     * [delayMillis]. Blank text clears the translation instead. The request reads the text when
     * it runs, so a burst of edits translates only the last one.
     */
    private fun scheduleTranslationLocked(delayMillis: Long): Launch {
        val previous = invalidateTranslationLocked()
        if (_state.value.recognizedText.isBlank()) {
            _state.update { it.copy(translatedText = "", isTranslating = false, translationFailed = false) }
            return Launch(previous, null)
        }
        val token = translationGeneration
        val candidate = scope.launch(start = CoroutineStart.LAZY) {
            val self = kotlinx.coroutines.currentCoroutineContext()[Job]
            if (delayMillis > 0) delay(delayMillis)
            val request = synchronized(lock) {
                if (closed || token != translationGeneration) return@launch
                val snapshot = _state.value
                if (snapshot.recognizedText.isBlank()) return@launch
                _state.value = snapshot.copy(isTranslating = true, translationFailed = false)
                snapshot
            }
            val result: Result<String, ServiceError> = try {
                translator.translate(
                    text = request.recognizedText,
                    source = request.effectiveTranslationSource,
                    target = request.translationTarget,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Err(ServiceError.UnknownError(e.javaClass.simpleName, e))
            }
            synchronized(lock) {
                if (closed || token != translationGeneration) return@launch
                _state.update { current ->
                    result.fold(
                        success = { current.copy(translatedText = it, isTranslating = false, translationFailed = false) },
                        failure = { current.copy(translatedText = "", isTranslating = false, translationFailed = true) },
                    )
                }
                if (translationJob === self) translationJob = null
            }
        }
        translationJob = candidate
        return Launch(previous, candidate)
    }

    /**
     * Starts recognition from a snapshot that already belongs to the caller while the lock is
     * held. The job is lazy so its slot is installed before any provider code can run.
     */
    private fun startOcrLocked(snapshot: OcrWorkspaceState): StartedOcr? {
        val image = snapshot.image ?: return null
        val providerId = snapshot.providerId ?: return null
        val previous = invalidateLocked()
        val token = generation
        // "Follow translation source" is a live policy, not a one-time adoption:
        // resolve it against the current source at execution time so a source
        // change since the provider was adopted is honoured by the next run.
        val requestLanguage = if (!languageChosenByUser && ocrSettings().recognitionLanguage.isBlank()) {
            defaultLanguage(snapshot.provider())
        } else {
            snapshot.language
        }
        editedDuringRecognition = false
        _state.value = snapshot.copy(
            language = requestLanguage,
            isRecognizing = true,
            error = null,
            recognizeAgainOffered = false,
        )
        val candidate = scope.launch(start = CoroutineStart.LAZY) {
            val self = kotlinx.coroutines.currentCoroutineContext()[Job]
            val outcome = extraction.extract(
                image = image,
                language = requestLanguage,
                serviceId = providerId,
            )
            beforePublication?.invoke(token)
            var published = false
            var translation: Launch? = null
            synchronized(lock) {
                if (!closed && token == generation && editedDuringRecognition &&
                    (outcome is OcrExtractionOutcome.Success || outcome == OcrExtractionOutcome.NoText)
                ) {
                    // The user typed while this ran. Their text wins; the new result is offered
                    // as a re-run instead of overwriting it.
                    _state.value = _state.value.copy(isRecognizing = false, recognizeAgainOffered = true)
                    if (ocrJob === self) ocrJob = null
                    lastGoodState = _state.value
                    published = true
                } else if (!closed && token == generation) {
                    // Re-check and commit under the same lock: no newer image, provider, re-run
                    // or close can become current between these lines.
                    _state.value = when (outcome) {
                        is OcrExtractionOutcome.Success -> {
                            val text = preprocessOcrText(outcome.result.text, ocrSettings())
                            _state.value.copy(
                                recognizedText = text,
                                recognizedLanguage = outcome.result.detectedLanguage
                                    ?.takeIf { it != LanguageCode.AUTO }
                                    ?: requestLanguage.takeIf { it != LanguageCode.AUTO },
                                isEdited = false,
                                isRecognizing = false,
                                error = null,
                                regions = outcome.result.regions,
                            )
                        }
                        OcrExtractionOutcome.NoText -> _state.value.copy(
                            recognizedText = "",
                            recognizedLanguage = null,
                            isEdited = false,
                            isRecognizing = false,
                            error = OcrWorkspaceError.NoText,
                            regions = emptyList(),
                        )
                        OcrExtractionOutcome.Timeout -> _state.value.copy(
                            isRecognizing = false,
                            error = OcrWorkspaceError.Timeout,
                        )
                        OcrExtractionOutcome.NoService -> _state.value.copy(
                            isRecognizing = false,
                            error = OcrWorkspaceError.NoProvider,
                        )
                        is OcrExtractionOutcome.Failure -> _state.value.copy(
                            isRecognizing = false,
                            error = OcrWorkspaceError.Failed(outcome.summary),
                        )
                    }
                    if (ocrJob === self) ocrJob = null
                    lastGoodState = _state.value
                    published = true
                    // New text means a new translation; a failed run keeps the text and its
                    // translation as they were.
                    if (outcome is OcrExtractionOutcome.Success || outcome == OcrExtractionOutcome.NoText) {
                        translation = scheduleTranslationLocked(delayMillis = 0L)
                    }
                }
            }
            translation?.go()
            if (!published) {
                afterPublication?.invoke(token)
                return@launch
            }
            afterPublication?.invoke(token)
        }
        ocrJob = candidate
        return StartedOcr(previous, candidate)
    }

    private fun OcrWorkspaceState.withProviders(providers: List<OcrProviderInfo>): OcrWorkspaceState {
        val configured = configuration().getActivePreset()
            ?.selectedServices
            ?.get(com.github.ahatem.qtranslate.api.plugin.ServiceRole.OCR)
        val selected = providerId
            ?.takeIf { id -> providers.any { it.id == id } }
            ?: configured?.takeIf { id -> providers.any { it.id == id } }
            ?: providers.firstOrNull()?.id
        val provider = providers.firstOrNull { it.id == selected }
        val language = if (languageChosenByUser &&
            (provider == null ||
                provider.languages.isEmpty() ||
                language in provider.languages ||
                language == LanguageCode.AUTO)
        ) {
            language
        } else {
            defaultLanguage(provider)
        }
        return copy(
            providers = providers,
            providerId = selected,
            languages = provider?.languages.orEmpty(),
            language = language,
        )
    }

    /**
     * Resolves the persisted recognition-language policy against [provider].
     *
     * Blank means "follow the translation source". An explicit tag wins when the provider
     * declares it. AUTO is passed through: it is the request contract's default and providers
     * such as System OCR resolve it internally even when their advertised list does not include
     * it. Anything unsupported falls back to AUTO, then to the provider's first language.
     */
    private fun defaultLanguage(provider: OcrProviderInfo?): LanguageCode {
        val languages = provider?.languages.orEmpty()
        if (languages.isEmpty()) return LanguageCode.AUTO
        val configured = ocrSettings().recognitionLanguage
        val resolved = if (configured.isNotBlank()) {
            resolveOcrLanguage(configured, translationSource(), languages)
        } else {
            translationSource()
        }
        if (resolved == LanguageCode.AUTO) return LanguageCode.AUTO
        if (resolved in languages) return resolved
        return languages.firstOrNull { it == LanguageCode.AUTO } ?: languages.first()
    }
}

/** The current provider descriptor, or null when none is usable. */
fun OcrWorkspaceState.provider(): OcrProviderInfo? = providers.firstOrNull { it.id == providerId }
