# Changes in this fork

## v0.11.2-hex.14

- **LoRA templates** (LoRA page → "LoRA templates"): save a combination of LoRAs with its own weights, per model kind (all Anima models share their templates, all MOSS-Image models theirs, ...). A template stores only its own copy: renaming it, adding/removing a LoRA, changing a weight or deleting the template never touches the LoRA files or the LoRAs in use, and the same LoRA can sit in several templates with different weights. A LoRA that is missing (or still pending conversion) is shown grey, kept in the template, and skipped when deploying.
- **Deploy** a template (asked each time): **replace** the mounted LoRAs (step accelerator LoRAs are kept) or **add** them to what is mounted (a LoRA in both takes the template's weight). Only LoRAs that exist are mounted; the prompt's trigger words follow as with a manual mount/unmount. **Unmount** takes only that template's LoRAs off again (step accelerators untouched) and keeps the template. Templates deployed by adding are marked deployed separately; a replace deploy clears the other marks.
- The current LoRAs can be saved as a template; LoRAs are added to a template from the model's list (step accelerators are never offered).
- Dark mode: the LoRA template pages and dialogs (and the LoRA list / online LoRA browser) now follow the app's own colours instead of the platform's white button strip and teal OK; the v31 theme copy got the accent colours it was missing.

## v0.11.2-hex.12

- **Prompt box scrolling, reworked**: past 18 lines the box scrolls inside itself, at the same 1:1 sensitivity as the page scroll, with a long inertial tail. Swiping no longer opens the keyboard (a flick only scrolls, a tap opens it), the caret lands exactly on the word that was tapped, text selection needs a 700 ms hold (a tap leaves it), and focusing only keeps the tapped line in view instead of pushing the whole 18-line box onto the screen - so the model row is no longer pinned and the bottom lines are no longer hidden behind the Generate button or the keyboard.
- **Model / LoRA import progress dialog**: it can be closed (the download keeps going and the progress moves to the notification bar). A finished online download is stored as a dimmed "pending conversion" entry; tap it to convert. Importing asks once more before converting to a format.
- **Per-model memory**: steps, canvas (ratio/size) and LoRA strengths are remembered per model and restored on switch; "Reset" in the advanced settings restores that model's defaults.
- The engine block reserve slider now shows its real 1000-4000 MB range.
- History: deleting a picture also removes its cache file and the pending copy; a bulk delete skips favourited pictures.
- MOSS defaults are now turbo4 / simple / 4 steps.
- Dark mode: dialog buttons use the theme accent, and switching between light and dark no longer leaves a bright system bar behind.

## v0.11.0-hex.43

- **History scrolling fixed**: thumbnails decode through a single low-priority queue instead of one thread per cell (the first entry and every filter change used to spawn 60 decoders at once); RGB_565 halves the thumbnail memory; cache widened to 240.
- **Engine keep-warm** (Settings, off by default): a low-priority thread re-touches the non-resident block files every 30 s so the page cache holds them; after idle a 1024² run no longer falls back to cold flash reads. Note the DSP's 32-bit address space caps resident blocks at ~22 for 1024² regardless of the reserve slider — that limit is hardware.

## v0.11.0-hex.42

- Fixed the screen jumping while dragging the size sliders with a picture on screen (fixed-width size label, no relayout when the computed size is unchanged).

## v0.11.0-hex.41

- **All NSFW checks tied to the adult switch**: with it on, the post-generation classifier, the minor-word prompt refusal and the album classifier are all skipped (before, a minor-word prompt still paid the classifier).
- Turning the adult switch **on** asks for the fingerprint/PIN (same flow as the private album); turning it off does not.
- **Engine block reserve slider** (1500–4000 MB, default 3500 = upstream): how much memory to leave before keeping engine blocks resident. Lower = more blocks resident = faster steps, at the cost of free memory.
- `History.save` reuses the PNG that `keep()` already compressed instead of compressing the same bitmap again (~0.5–1 s per picture).

## v0.11.0-hex.40

- The preview's separate "move to private" button is gone (the move dialog covers it); multi-select's button is now **Move to** with a dialog: private / photorealistic / anime / 3D / NSFW / uncategorized — to fix the automatic classification in bulk.

## v0.11.0-hex.39

- **The local API reads the live steps from the slider** (it used to read the saved prefs, which only update when a picture is generated in the app — the API kept the old value until then). `/props` too.

## v0.11.0-hex.38

- **Album NSFW threshold**: a slider in Settings (5-95 %, default 50 %) controls the NSFW decision when classifying the album. The filter at generation time keeps its own fixed threshold.

## v0.11.0-hex.37

- **Album classification folders fixed**: categorized pictures move into `history/写实`, `history/动漫`, `history/3D`, `history/NSFW` (an earlier build wrongly used the model directory). Pictures misplaced there are moved back into the history automatically when the history page opens.
- The history list cache notices files moving between the category folders.

## v0.11.0-hex.36

- **Private album**: fingerprint first, PIN as a fallback; every entry into the private album asks again (no "verified for this session" state).
- Changing the PIN verifies the old one first; setting a PIN shows it in plain text and asks twice against typos.
- **NSFW switches**: "ask before the NSFW category" and "NSFW pictures only in the NSFW category". Turning either *off* asks for fingerprint/PIN; turning them on does not.

## v0.11.0-hex.35

- Fixed a crash when opening the history (index out of bounds while painting the category chips).

## v0.11.0-hex.34

- **Album classification**: CLIP zero-shot recognition of photorealistic / anime / 3D, NSFW by the app's own detector; categories go into the picture's metadata and can be moved into category folders in one tap. The CLIP image encoder (~83 MB) is downloaded on demand; the text embeddings (3x512 floats) ship in the assets.
- Manual "set category" in the picture preview; category filter chips in the history (all / 写实 / 动漫 / 3D / NSFW / uncategorized).
- Same-family model switches (MOSS to MOSS, Anima to Anima, ...) keep the current steps instead of resetting them.

## v0.11.0-hex.33

- Fixed steps accumulating on every model switch (4-8-12...) and the empty history grid (adapter not attached).

## v0.11.0-hex.32

- The history grid is a RecyclerView now: item recycling, no full-screen flicker on multi-select/delete, paged at 60 with a "load more" button.

## v0.11.0-hex.31

- The model picker filters by model family (MOSS-Image / Anima / Krea 2 ...) and the history carries a `model_id` so old and new records both group correctly.

## v0.11.0-hex.30

- **History performance**: thumbnails are decoded downsampled in the background (240 px target, LruCache), the list is paged (60 per page, "Load more"); multi-select no longer rebuilds the grid on every tap (only the tapped cell's background and the count change).
- **Share**: multi-select share and ZIP both pack the selection into a ZIP and send it through the system chooser (`ACTION_SEND_MULTIPLE` often doesn't open on ColorOS).

## v0.11.0-hex.29

- **MOSS LoRA import fixed**: `MOSS_KEY` now accepts kohya's underscore keys as well as ComfyUI's dotted ones:
  - `layers.0.proj.q` / `diffusion_model.layers.0.proj.q` / `transformer.layers.0.proj.q` (ComfyUI)
  - `lora_unet_layers_0_proj_q` (kohya, e.g. `Mossrank16.safetensors`)
  The model-kind detection uses the same regex, so such a file is now classified as MOSS instead of failing with `unsupported LoRA format`.
- When no key matches, the log now prints the first keys of the file (`lora: no key matched; first keys: …`).

## v0.11.0-hex.28

- Always-2× upscale: the original picture is no longer written to the history (only the upscaled one; falls back to the original if upscaling fails).
- Upscaled pictures carry `upscaled_from_w/h`; both the main preview and the history show "original resolution" and "upscaled resolution".
- Model picker dialogs use a themed title (visible in the light theme).

## v0.11.0-hex.27

- The upscale button is split into **Once** and **Always 2×**; with Always on, every generated picture is upscaled and only the upscaled one is returned (API included).
- Light theme: model picker text is readable.

## v0.11.0-hex.26

- Hy-MT3 output cleanup: trailing `[end of text]`, `</td>`, `</startoftext>` and any other `<…>` tokens are stripped.

## v0.11.0-hex.25

- Hy-MT3 prompt templates (`$1` = the text from the box), with the default "pure translation" system prompt so the model does not continue the input as an opening sentence.

## v0.11.0-hex.23

- Hy-MT3 download: `Range` resume, retries (backoff), source fallback, longer timeouts.

## v0.11.0-hex.22

- Model import: the picked file is copied into the app's private storage before conversion. Passing `/proc/<pid>/fd/<n>` to the converter child process is denied by SELinux on Android (`EACCES`), which made every import fail after ~1 s.

## v0.11.0-hex.21

- First public build of this fork: local 8081 API, translation card, keep-alive, history, light theme.
