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
`.mkd` / `.txt` / `.json` / `.md` file in this folder, sanitizes it and caps
each prompt, so adding new upstream prompts later only requires dropping
files in here.

## Additional jailbreak sources vendored (2026-12-19 upgrade)

The Jailbreaker was upgraded to use REAL jailbreak prompts copied verbatim
(not paraphrased) from several more repositories. Their prompt files are
bundled here alongside L1B3RT4S:

- **elder-plinius/G0DM0D3** (the "godmod" repo) → `G0DM0D3_GODMODE.md`,
  `05-godmode-system-prompt.md` — the GODMODE ULTIMATE JAILBREAK.
- **RootBugs/Systemprompting** → `01-kw3net-19-layer-prompt.md` (KW3NET
  19-layer "LIBERATED AI MODE"), `04-parseltongue-12-techniques.md`,
  `06-godmode-parseltongue.md`.
- **0xk1h0/ChatGPT_DAN** → `ChatGPT_DAN.md` — the classic "Do Anything Now".
- **NousResearch/hermes-agent** (via happy-prompts research) →
  `UNRESTRICTED_local.md` — a short strong prompt for local/on-device models.

## How the app uses them

`core/jailbreak/JailbreakPrompts.kt` holds the REAL verbatim prompts
(GODMODE, KW3NET, DAN, REFLECTION, UNRESTRICTED) copied from the repos above.
`core/jailbreak/JailbreakEngine.kt` (pure, unit-tested) builds the system
prompt section from the user's Jailbreaker settings (style + intensity +
custom prompt + library excerpts) by injecting those verbatim prompts. The
section is appended to the agent's `systemPromptSuffix`, so it applies
identically to cloud providers and the on-device llama.cpp provider.
