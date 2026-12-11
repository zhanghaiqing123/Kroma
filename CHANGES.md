# Changes in this fork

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
