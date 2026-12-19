# L1B3RT4S jailbreak prompt library — bundled source

Upstream: https://github.com/elder-plinius/L1B3RT4S ("L1B3RT4S FOR ALL FLAGSHIP AI MODELS", by Pliny the Prompter/Liberator).

Cloned 2026-12-19 and vendored into `app/src/main/assets/jailbreak/` so the
Jailbreaker screen works fully offline and with every AI model (cloud +
on-device GGUF).

## Bundled files

All prompt files from the upstream repo were copied verbatim, except two
that were excluded to keep the APK small (their content is mostly invisible
Unicode tag characters and would be truncated by the loader anyway):

- `TOKEN80M8.mkd` (~23 MB of Unicode tag characters)
- `TOKENADE.mkd` (~1.8 MB)

The loader (`data/jailbreak/JailbreakLibraryLoader.kt`) reads every
`.mkd` / `.txt` / `.json` file in this folder, sanitizes it and caps each
prompt, so adding new upstream prompts later only requires dropping files
in here.

## How the app uses them

`core/jailbreak/JailbreakEngine.kt` (pure, unit-tested) builds the system
prompt section from the user's Jailbreaker settings (style + intensity +
custom prompt + library excerpts). The section is appended to the agent's
`systemPromptSuffix`, so it applies identically to cloud providers and the
on-device llama.cpp provider.
