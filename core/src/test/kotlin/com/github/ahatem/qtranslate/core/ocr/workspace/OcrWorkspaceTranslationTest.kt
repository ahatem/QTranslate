package com.github.ahatem.qtranslate.core.ocr.workspace

import com.github.ahatem.qtranslate.api.language.LanguageCode
import com.github.ahatem.qtranslate.api.ocr.ImageData
import com.github.ahatem.qtranslate.api.ocr.OCRResponse
import com.github.ahatem.qtranslate.api.plugin.Service
import com.github.ahatem.qtranslate.api.plugin.ServiceError
import com.github.ahatem.qtranslate.api.plugin.ServiceRole
import com.github.ahatem.qtranslate.api.plugin.SupportedLanguages
import com.github.ahatem.qtranslate.core.main.mvi.RecordingOcrService
import com.github.ahatem.qtranslate.core.main.mvi.Silent353Factory
import com.github.ahatem.qtranslate.core.ocr.OcrExtractionUseCase
import com.github.ahatem.qtranslate.core.ocr.OcrServiceCatalog
import com.github.ahatem.qtranslate.core.settings.data.ActiveServiceManager
import com.github.ahatem.qtranslate.core.settings.data.Configuration
import com.github.ahatem.qtranslate.core.settings.data.OcrSettings
import com.github.ahatem.qtranslate.core.settings.data.ServicePreset
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The workspace's own translation and its automatic re-recognition. */
@OptIn(ExperimentalCoroutinesApi::class)
class OcrWorkspaceTranslationTest {

    private val scopes = mutableListOf<CoroutineScope>()

    @AfterTest
    fun closeScopes() {
        scopes.forEach { it.cancel() }
    }

    @Test
    fun `recognized text is translated from the language it was recognized in`() = runTest {
        val ocr = RecordingOcrService()
        ocr.responder = { Ok(OCRResponse("bonjour", detectedLanguage = LanguageCode.FRENCH)) }
        val fixture = fixture(this, ocr, target = LanguageCode.GERMAN)

        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()

        val state = fixture.store.state.value
        assertEquals(listOf(Call("bonjour", LanguageCode.FRENCH, LanguageCode.GERMAN)), fixture.translator.calls)
        assertEquals("de:bonjour", state.translatedText)
        assertFalse(state.isTranslating)
        assertFalse(state.translationFailed)
    }

    @Test
    fun `an explicit From is sent as it is`() = runTest {
        val ocr = RecordingOcrService()
        ocr.responder = { Ok(OCRResponse("bonjour", detectedLanguage = LanguageCode.FRENCH)) }
        val fixture = fixture(this, ocr, source = LanguageCode.SPANISH)

        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()

        assertEquals(LanguageCode.SPANISH, fixture.translator.calls.single().source)
    }

    @Test
    fun `edits are translated once typing pauses`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()
        fixture.translator.calls.clear()

        fixture.store.updateText("h")
        advanceTimeBy(300)
        fixture.store.updateText("he")
        advanceTimeBy(300)
        fixture.store.updateText("hello")
        advanceTimeBy(599)
        runCurrent()
        assertTrue(fixture.translator.calls.isEmpty(), "still typing")

        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("hello"), fixture.translator.calls.map { it.text }, "only the last edit is translated")
        assertEquals("en:hello", fixture.store.state.value.translatedText)
    }

    @Test
    fun `translate now skips the pause`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()
        fixture.translator.calls.clear()

        fixture.store.updateText("hello")
        fixture.store.translateNow()
        runCurrent()

        assertEquals(listOf("hello"), fixture.translator.calls.map { it.text })
        advanceUntilIdle()
        assertEquals(1, fixture.translator.calls.size, "the pending debounced request was superseded")
    }

    @Test
    fun `a newer translation is never overwritten by a slower older one`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        val slow = CompletableDeferred<Unit>()
        fixture.translator.responder = { text, _, target ->
            if (target == LanguageCode.ENGLISH) slow.await()
            Ok("${target.tag}:$text")
        }
        fixture.store.openImage(fixture.image, "capture")
        runCurrent()
        assertTrue(fixture.store.state.value.isTranslating)

        fixture.store.selectTranslationTarget(LanguageCode.GERMAN)
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()

        assertEquals("de:recognized text", fixture.store.state.value.translatedText)
        assertEquals(LanguageCode.GERMAN, fixture.store.state.value.translationTarget)
    }

    @Test
    fun `a failed translation keeps the text and says so`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        fixture.translator.responder = { _, _, _ -> Err(ServiceError.NetworkError("offline")) }

        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()

        val state = fixture.store.state.value
        assertEquals("recognized text", state.recognizedText)
        assertEquals("", state.translatedText)
        assertTrue(state.translationFailed)
        assertFalse(state.isTranslating)

        fixture.translator.responder = { text, _, target -> Ok("${target.tag}:$text") }
        fixture.store.translateNow()
        advanceUntilIdle()
        assertFalse(fixture.store.state.value.translationFailed, "retrying clears the failure")
    }

    @Test
    fun `a new image clears the old translation and stops the one in flight`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        val never = CompletableDeferred<Unit>()
        fixture.store.openImage(fixture.image, "first")
        advanceUntilIdle()
        assertEquals("en:recognized text", fixture.store.state.value.translatedText)

        fixture.translator.responder = { text, _, target -> never.await(); Ok("${target.tag}:$text") }
        fixture.store.updateText("edited")
        fixture.store.translateNow()
        runCurrent()
        assertTrue(fixture.store.state.value.isTranslating)

        val ocrGate = CompletableDeferred<Unit>()
        (fixture.ocr).responder = { ocrGate.await(); Ok(OCRResponse("second image")) }
        fixture.store.openImage(fixture.image, "second")
        runCurrent()

        val state = fixture.store.state.value
        assertEquals("", state.translatedText, "the old translation belongs to the old image")
        assertFalse(state.isTranslating)
    }

    @Test
    fun `blank text has no translation and makes no request`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()
        fixture.translator.calls.clear()

        fixture.store.updateText("   ")
        advanceUntilIdle()

        assertEquals("", fixture.store.state.value.translatedText)
        assertTrue(fixture.translator.calls.isEmpty())
    }

    @Test
    fun `text handed over from a capture is translated straight away`() = runTest {
        val fixture = fixture(this, RecordingOcrService())

        fixture.store.openWithResult(
            image = fixture.image,
            label = "capture",
            text = "konnichiwa",
            regions = emptyList(),
            recognizedLanguage = LanguageCode.JAPANESE,
        )
        advanceUntilIdle()

        assertEquals(listOf(Call("konnichiwa", LanguageCode.JAPANESE, LanguageCode.ENGLISH)), fixture.translator.calls)
        assertTrue(fixture.ocr.requests.isEmpty(), "handed-over text is not recognized again")
    }

    @Test
    fun `swapping with From on Auto puts the recognized language in To`() = runTest {
        val ocr = RecordingOcrService()
        ocr.responder = { Ok(OCRResponse("bonjour", detectedLanguage = LanguageCode.FRENCH)) }
        val fixture = fixture(this, ocr, target = LanguageCode.GERMAN)
        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()

        fixture.store.swapTranslationLanguages()
        advanceUntilIdle()

        val state = fixture.store.state.value
        assertEquals(LanguageCode.GERMAN, state.translationSource)
        assertEquals(LanguageCode.FRENCH, state.translationTarget)
        assertEquals(Call("bonjour", LanguageCode.GERMAN, LanguageCode.FRENCH), fixture.translator.calls.last())
    }

    @Test
    fun `changing the engine recognizes the image again`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()

        fixture.store.selectProvider("second")
        assertTrue(fixture.store.state.value.isRecognizing)
        advanceUntilIdle()

        assertEquals(1, fixture.second.requests.size)
        assertFalse(fixture.store.state.value.recognizeAgainOffered)
    }

    @Test
    fun `changing the recognition language recognizes the image again`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()
        fixture.store.selectProvider("second")
        advanceUntilIdle()

        fixture.store.selectLanguage(LanguageCode.JAPANESE)
        advanceUntilIdle()

        assertEquals(LanguageCode.JAPANESE, fixture.second.requests.last().language)
        assertEquals(2, fixture.second.requests.size)

        fixture.store.selectLanguage(LanguageCode.JAPANESE)
        advanceUntilIdle()
        assertEquals(2, fixture.second.requests.size, "choosing the same language again does nothing")
    }

    @Test
    fun `with edits, changing the engine offers to recognize again instead`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()
        fixture.store.updateText("corrected")

        fixture.store.selectProvider("second")
        advanceUntilIdle()

        val state = fixture.store.state.value
        assertEquals("corrected", state.recognizedText)
        assertTrue(state.recognizeAgainOffered)
        assertTrue(fixture.second.requests.isEmpty())

        fixture.store.runOcr()
        assertFalse(fixture.store.state.value.recognizeAgainOffered, "accepting the offer clears it")
        advanceUntilIdle()
        assertEquals("recognized text", fixture.store.state.value.recognizedText)
    }

    @Test
    fun `typing during an automatic re-run keeps the typed text`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        fixture.store.openImage(fixture.image, "capture")
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        fixture.second.responder = { gate.await(); Ok(OCRResponse("from the second engine")) }

        fixture.store.selectProvider("second")
        runCurrent()
        fixture.store.updateText("typed meanwhile")
        gate.complete(Unit)
        advanceUntilIdle()

        val state = fixture.store.state.value
        assertEquals("typed meanwhile", state.recognizedText)
        assertTrue(state.isEdited)
        assertFalse(state.isRecognizing)
        assertTrue(state.recognizeAgainOffered, "the discarded result is one click away")
        assertEquals("en:typed meanwhile", state.translatedText)
    }

    @Test
    fun `closing stops a translation in flight`() = runTest {
        val fixture = fixture(this, RecordingOcrService())
        val never = CompletableDeferred<Unit>()
        fixture.translator.responder = { text, _, target -> never.await(); Ok("${target.tag}:$text") }
        fixture.store.openImage(fixture.image, "capture")
        runCurrent()
        assertTrue(fixture.store.state.value.isTranslating)

        fixture.store.close()

        assertFalse(fixture.store.state.value.isTranslating)
        never.complete(Unit)
        advanceUntilIdle()
        assertEquals("", fixture.store.state.value.translatedText)
    }

    private data class Call(val text: String, val source: LanguageCode, val target: LanguageCode)

    private class RecordingTranslator : OcrWorkspaceTranslator {
        val calls = mutableListOf<Call>()
        var responder: suspend (String, LanguageCode, LanguageCode) -> Result<String, ServiceError> =
            { text, _, target -> Ok("${target.tag}:$text") }

        override suspend fun translate(
            text: String,
            source: LanguageCode,
            target: LanguageCode,
        ): Result<String, ServiceError> {
            calls += Call(text, source, target)
            return responder(text, source, target)
        }
    }

    private class Fixture(
        val image: ImageData,
        val store: OcrWorkspaceStore,
        val ocr: RecordingOcrService,
        val second: RecordingOcrService,
        val translator: RecordingTranslator,
    )

    private fun fixture(
        scope: TestScope,
        ocr: RecordingOcrService,
        source: LanguageCode = LanguageCode.AUTO,
        target: LanguageCode = LanguageCode.ENGLISH,
    ): Fixture {
        val runtime = CoroutineScope(
            SupervisorJob() + scope.coroutineContext[kotlin.coroutines.ContinuationInterceptor]!!
        )
        scopes += runtime
        val second = RecordingOcrService(
            key = "second",
            name = "Second OCR",
            supportedLanguages = SupportedLanguages.Specific(setOf(LanguageCode.ENGLISH, LanguageCode.JAPANESE)),
        )
        val preset = ServicePreset(
            id = "preset",
            name = "preset",
            selectedServices = mapOf(ServiceRole.OCR to "ocr"),
        )
        val configuration = MutableStateFlow(
            Configuration.DEFAULT.copy(
                servicePresets = listOf(preset),
                activeServicePresetId = preset.id,
                ocr = OcrSettings(recognitionLanguage = "en"),
            )
        )
        val serviceFlow = MutableStateFlow(mapOf<String, Service>("ocr" to ocr, "second" to second))
        val catalog = OcrServiceCatalog(
            activeServices = serviceFlow,
            configuration = configuration,
            scope = runtime,
            logger = Silent353Factory.getLogger("catalog"),
        )
        val translator = RecordingTranslator()
        val store = OcrWorkspaceStore(
            scope = runtime,
            extraction = OcrExtractionUseCase(ActiveServiceManager(serviceFlow, configuration), Silent353Factory),
            catalog = catalog,
            configuration = { configuration.value },
            ocrSettings = { configuration.value.ocr },
            translationSource = { source },
            translator = translator,
            translationTarget = target,
        )
        return Fixture(ImageData(byteArrayOf(1, 2, 3), "png", 100, 50), store, ocr, second, translator)
    }
}
