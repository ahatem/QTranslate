# Screen OCR and the OCR Workspace

QTranslate has one OCR pipeline with several ways in. Every workflow chooses a provider through
the normal service-preset system and uses the same OCR extraction and text-preprocessing code.
Workflows differ only in where the image comes from and what happens to the text.

## Capturing a region

**Screen OCR** (`Ctrl+I` by default) dims the desktop and keeps the selection at full brightness,
so the text being selected stays readable. A hint at the top of the display under the pointer says
how to select and how to leave.

- Drag to select. Releasing the mouse only finishes the selection: nothing is captured yet.
- Drag inside the selection to move it, or drag an edge or corner to resize it. Pressing away from
  the selection starts a new one; it never throws the capture away.
- Arrow keys move the selection by one pixel, or ten with **Shift**. **Ctrl+arrows** resize it.
- The size badge shows real pixels. On a scaled display the crop comes from the display's full
  resolution, so OCR sees every pixel.
- **Enter** or a double-click on the selection confirms it. **Esc** cancels.

The toolbar beside the selection offers Translate, Copy Text, Workspace and Cancel. The **⋯** menu
holds Copy Image, Save Image and Re-crop. **Settings → OCR → Confirming a screen selection**
chooses what Enter and a double-click do, and that action's button is the highlighted one:

| Setting | Confirming |
|---|---|
| **Show the action toolbar** | Translates, like the Translate button. This is the default. |
| **Translate the recognized text** | Recognizes and translates, using the configured destination. |
| **Copy recognized text** | Recognizes and copies the text. No translation window opens. |
| **Copy the selected image** | Puts the image on the clipboard. OCR does not run. |
| **Open the OCR Workspace** | Sends the image to the OCR Workspace and recognizes it there. |

While a Translate or Copy Text capture recognizes, a small **Recognizing text…** chip appears beside the
capture after a moment. Its **Cancel** stops the request and puts the windows back.

If recognition finds no text, fails or times out, the capture is not lost: the OCR Workspace opens
with the image and the reason, so a different language or service can be tried without capturing
again. Images pasted or dropped into the main input take the same path.

### The OCR button in the main window

The button's main part runs the saved workflow. Its menu names what each entry does:

- Capture and Translate, Capture and Copy Text, Capture and Copy Image, Capture to Workspace
- Open OCR Workspace, Open Image…, Paste Image (no capture)
- OCR Settings…

### Workflow shortcuts

Every workflow can also be bound in **Settings → Keyboard & Hotkeys**:

- Screen OCR — Default
- Screen OCR — Show Actions
- Screen OCR — Translate
- Screen OCR — Translate to Quick Translate
- Screen OCR — Translate to Main Window
- Screen OCR — Open Workspace
- Screen OCR — Copy Text
- Screen OCR — Copy Image

Only Screen OCR — Default has a key out of the box (`Ctrl+I`, or `Ctrl+Shift+O` in the Modern
preset). The others ship unassigned so QTranslate does not take system-wide key combinations from
other programs.

Capture-only shortcuts fire only while the selection overlay is open and are never installed
globally or in the main window: Translate, Copy Text (also **Ctrl+C**), Copy Image, Save Image,
Re-crop and Cancel. Enter runs the primary action and Escape cancels.

## Translation destinations

When an OCR workflow translates, **Settings → OCR → Translate to** chooses:

- **Main Window**: writes the prepared OCR text to the main input and translates there.
- **Quick Translate**: uses the same popup, request ownership, cancellation, comparison, history
  and auto-copy behavior as the Quick Translate hotkey.
- **OCR Workspace**: opens the workspace with the text, editable, and translates it there.

The destination has no effect on Copy Image.

## OCR Workspace

The workspace is a compact utility window, separate from the main translator. It accepts a
captured region, an image file, an image pasted from the clipboard or dropped on it, and a result
handed over by a capture workflow.

Without an image the window is a single drop target with Capture, Open Image… and Paste Image.
Once there is an image, it shows the image beside its text.

**Header.** Capture, Open Image… and Paste Image, then the OCR service and the recognition
language. The **⋯** menu holds Copy Image, Save Image and OCR Settings. When the window is narrow,
Open and Paste move into that menu and the pickers get narrower before Capture is cut off.

**Problems** appear in a banner under the header, with the buttons that fix them:

| Situation | Offered |
|---|---|
| No text found | Change Language, Change Service (each only when there is another to choose) |
| Recognition failed or timed out | Try Again, Change Service |
| No OCR service set up | OCR Settings… |
| The service or language changed after the text was edited | Recognize Again |

Short notices, such as "Image saved.", use the same banner and clear themselves.

**Image.** Zoom, fit and actual size (the zoom level's tooltip gives the image size), plus an
optional overlay of OCR boxes. While the image loads or is recognized, the progress and a
**Cancel** button float over it.

**Recognized text** is editable. Its heading notes the recognized language, or that the text was
edited, beside Copy and Listen. Clicking an OCR box selects its text, and moving the caret
highlights the box.

**Translation.** From and To sit in the section heading, beside Copy and Listen. The workspace
translates on its own through the active translation service; it does not touch the main window's
text, languages or history.

- Recognized or handed-over text is translated straight away. Edits are translated once typing
  pauses. **Ctrl+Enter** translates now.
- From on Auto-Detect uses the language the OCR run recognized.
- While a new translation comes, the previous one stays visible, dimmed. A failed translation
  offers **Try Again**.
- A newer request always wins, and a new image drops the old translation.

**Open in Main Window** hands the text, its languages and its translation request to the main
window, which is where it joins the history. Its menu also offers **Send to Quick Translate**.
Both hand over the recognized or edited **source** text, never the translation, so the receiving
window translates the same source→target pair instead of translating the result again.

### Re-running recognition

Changing the OCR service or recognition language recognizes the image again, as long as the text
has no edits. With edits, the workspace keeps them and offers **Recognize Again** in the banner
instead. **Ctrl+R** recognizes again at any time. Text typed while a recognition is running is
never overwritten by its result; the workspace offers a re-run instead.

The recognized text keeps the language of the OCR run that produced it: the provider's detected
language, or the recognition language that was requested. Changing the language picker prepares
the next run and does not change the language that Listen uses for text already on screen.

### Keyboard

| Keys | Action |
|---|---|
| `Ctrl+R` | Recognize again |
| `Ctrl+Enter` | Translate now |
| `Ctrl+O` / `Ctrl+V` | Open or paste an image (Ctrl+V pastes text normally inside a text box) |
| `Ctrl+S` | Save the image |
| `Ctrl+0` / `Ctrl+1` | Fit / actual size |
| `Ctrl+=` / `Ctrl+-` | Zoom in / out |
| `Esc` | Cancel recognition, then cancel translation, then close |

## Text preprocessing

**Settings → OCR → Remove line breaks from recognized OCR text** applies the same line-break policy
as the normal input and Quick Translate. It is off by default, so paragraph structure is kept. The
fast copy and translate workflows use the same preprocessing as the workspace.

## Structured OCR geometry

Providers may implement the optional `StructuredOCR` interface in `:api`. It returns the same text
plus line, word or block rectangles in original-image pixels. It is a separate capability rather
than new fields on `OCRResponse`, so text-only plugins keep working without recompiling and no
provider has to invent coordinates.

With geometry the workspace can draw OCR boxes and link image regions to their text. Providers
that only return text still work; the overlay checkbox stays disabled. The bundled System OCR
provider returns line geometry on Windows when the engine supplies word rectangles.

## Ownership and privacy

OCR requests are owned by the store or workspace that started them. A newer request cancels and
supersedes an older one, and a late result from a superseded request cannot change state. The
workspace's translations follow the same rule. Closing the workspace cancels its work and stops
its callbacks.

Logs contain provider names, image dimensions, language tags, character counts and error types.
They never contain image data, recognized text or translations.
