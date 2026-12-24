# AGENTS.md

## Repository & Toolchain

- **Layout:** Git root is the repo root; the Gradle project is `tbs-ai-integration/`. Run every `./gradlew` command from there.
- **Java 21:** On local desktop, system `/usr/bin/java` is Java 25 so `gradle.properties` pins `org.gradle.java.home=/opt/jdk-21` (use `java21` or `/opt/jdk-21/bin/*` for standalone tools). In the cloud devbox VM, `/opt/jdk-21` does not exist and OpenJDK 21 lives at `/usr/lib/jvm/java-21-openjdk-amd64` — pass `-Dorg.gradle.java.home=/usr/lib/jvm/java-21-openjdk-amd64` to `./gradlew` instead of editing `gradle.properties`.
- **TBS dependency:** `thebrokenscript.jar` (~298 MB, `2.0.5-hotfix+mc1.21.1-build.3850`) lives in the repo root and is git-ignored; `build.gradle` compiles against `../thebrokenscript.jar` and `libs/brokencore.jar` (extracted from it). In a fresh cloud VM, fetch it via `gdrive readonly download 1vgFRBnKDPclcV6fN_KJpVEi790xOwHks --out thebrokenscript.jar`.

## Developer Commands

Run from `tbs-ai-integration/`:

```bash
./gradlew build            # jar + tests + verifyJarContents (via check)
./gradlew test
./gradlew test --tests "net.tbsai.TbsAiTests.testCatalogHasExact90Events"

# Dev client with TBS
cp ../thebrokenscript.jar run/mods/ && ./gradlew runClient
```

- `verifyJarContents` fails on any `net/thebrokenscript`, `net/minecraft`, or `kotlin` entry in the mod jar or an unexpanded `neoforge.mods.toml` version (`version` in `build.gradle` is the single source of truth via `processResources`); keep `thebrokenscript.jar`, `libs/brokencore.jar`, and `kotlin-stdlib` `compileOnly`.
- `ArchitectureAndHygieneTests` (part of `./gradlew test` / `build`) enforces module import boundaries (`NullContract`, `ChatTurnOrchestrator`, `ConfigDraftSession`), bans `System.out`/`System.err` and `BCConfigs` setters in `src/main`, and checks `en_us.json`/`ru_ru.json` key parity.
- Keep `addModdingDependenciesTo(sourceSets.test)`; unit tests use Minecraft classes such as `CompoundTag`.
- Run `runClient` detached (`setsid nohup ./gradlew runClient ... &`); a foreground shell timeout can SIGTERM the client. Check with `pgrep -f '[d]evlaunch'`, never `pgrep -af java` (dumps full classpath).

## Architecture

- `TbsAiMod` registers `TbsAiConfig` (`tbsai-common.toml`), `ChatHandler` (chat, tick, logout, shutdown events), `/tbsai` commands (`resetmemory`, `memory`, `reload` [perm 2], `test`, `event <id>` [perm 2]), and client-only `ClientSetup` (`IConfigScreenFactory` → `TbsAiConfigScreen`).
- Chat flow: thin NeoForge `ChatHandler` forwards `ServerChatEvent` (`LOWEST`), `ServerTickEvent.Post`, logout, shutdown, and `/tbsai event` into `ChatTurnOrchestrator`, which interacts with Minecraft/TBS solely through `TbsWorldAdapter` (`MinecraftTbsWorldAdapter` in production, in-memory adapter in JUnit). `ChatTurnOrchestrator` owns dialogue/native priority, in-flight/pending serialization, world-state and summary prompts, tick scheduling, persisted event & reputation rate limits, failure fallbacks, and typed `EventOutcome` reporting.
- `LlmManager` builds `HttpLlmClient` with `GeminiDialect` for `ProviderType.GEMINI` and `OpenAiDialect` for `CHATGPT`, `GROQ`, `DEEPSEEK`, `NVIDIA_NIM`, and `OPENAI_COMPATIBLE`. Preset providers always use `ProviderType.getDefaultBaseUrl()` and ignore `TbsAiConfig.BASE_URL` (used only when `provider.isCustomBaseUrl()`). Client instances are recreated only on config load/reload and `/tbsai reload`.
- `HttpLlmClient` owns the shared `HttpClient`, non-blocking `delayedExecutor` 429/5xx retries, secret redaction, latency measurement, and canonical `testConnection()` probe. `OpenAiDialect` retries once without `response_format` on HTTP 400/422 errors mentioning `response_format`/`json_object` (needed for some NVIDIA NIM / custom models).
- `NullContract` is the pure-Java single source of truth (zero MC/TBS/config imports) for the 90-ID event catalog, 18-ID destructive subset, canon/glitch phrases, reputation/line bounds, system-prompt generation (combining persona or `SYSTEM_PROMPT_OVERRIDE` with the event/JSON contract), and `LlmResponse` parsing/clamping.

## TBS API & Runtime Contracts

- **Verified TBS/BrokenCore FQCNs (check here and `MinecraftTbsWorldAdapter` before running `javap`):** `net.thebrokenscript.brokencore.api.dsl.{ChatUtil, PlayerUtil}`, `net.thebrokenscript.brokencore.api.event.RandomEvent`, `net.thebrokenscript.brokencore.api.registry.BCRegistries`, `net.thebrokenscript.brokencore.api.responses.ChatResponse`, `net.thebrokenscript.brokencore.impl.config.BCConfigs`, `net.thebrokenscript.api.ext.PlayerExt`, `net.thebrokenscript.data.PlayerVariables`, `net.thebrokenscript.util.ReputationEnum`.
- **Random events:** Registered in `BCRegistries.EVENT`; only IDs in `NullContract.getEventCatalog()` may run (never story events). `MinecraftTbsWorldAdapter.runCatalogEvent(...)` always calls `randomEvent.canExecute(level, player, player.position())` before `run(...)`, on the server thread, inside `try/catch(Throwable)`. Event cooldown and rolling 1-hour history persist in `TbsAiMemoryData` NBT.
- **Reputation:** TBS stores `PlayerVariables.entityReputation` (`0..100`, default `50`; `BAD < 25`, `NORMAL 25..75`, `GOOD >= 76`). `MinecraftTbsWorldAdapter.applyReputationDelta(...)` updates via `PlayerExt.INSTANCE.getVars(player)` → `setEntityReputation(...)` → `PlayerExt.INSTANCE.syncVars(player)` inside `try/catch(Throwable)`. `ChatTurnOrchestrator` enforces rate limits (4 non-native player messages + 3 min cooldown + `±10` max step) persisted in `TbsAiMemoryData`.
- **Native chat priority:** When `TbsAiConfig.RESPECT_NATIVE_RESPONSES` and `BCConfigs.INSTANCE.getServer().getChat().getEnableChatResponses()` are true, iterate `BCRegistries.CHAT_RESPONSE` and skip the LLM (and do not advance `messagesSinceRepChange`) on `response.check(msg) && response.shouldExecute(level, player)`. Never call TBS config setters.
- **Cave sounds:** Played via `PlayerUtil.sendSound(player, SoundEvents.AMBIENT_CAVE, 10.0f, 0.0f, SoundSource.MASTER, ...)` to match vanilla TBS Null responses (`HelloResponse`/`CanYouSeeMeResponse`).
- **Secrets:** Never log raw API keys; use `TbsAiConfig.sanitize(text, extraSecrets...)`. Use `TbsAiMod.LOGGER`, never `System.out`.

## GUI Conventions

- `ConfigDraftSession` (widget-free) owns unsaved draft edits, provider switching, `customBaseUrl` preservation, dirty/reset tracking, single-source `TbsAiConfig` bound clamping, unsaved-key redaction, and `(ProviderType, normalizedBaseUrl)`-keyed `ModelScanCache` with in-flight deduplication and stale-provider protection.
- `Minecraft.setScreen(parent)` re-runs `init()`; `TbsAiConfigScreen` and `ModelSelectScreen` bind live widget edits to `ConfigDraftSession` so returning from child screens preserves edits without duplicating state.
- `AbstractSelectionList.clearEntries()` is protected in NeoForge 21.1.x; use `ModelSelectScreen.ModelList.clearModels()`.
- No keybind or command opens the config screen: Mods → TBS AI Integration → Настройки. Model scan can list deprecated/unavailable models; confirm with Test Connection before saving.

## Live GUI Testing (`runClient`)

- TBS rewrites the window title to `err.<o>` in both environments; find the window by class: `xdotool search --class Minecraft`.
- **Local desktop (`DISPLAY=:0`, Xwayland):**
  - Fullscreen 1920×1080 at `(0,0)`. Check `run/options.txt` before clicking: with `guiScale:2`, Screen space is 960×540, so double widget coordinates for `xdotool`.
  - Activate the window first (`xdotool windowactivate <id>` or Alt+Tab), or clicks land in overlapping windows.
  - Screenshots: `spectacle -b -o /tmp/<name>.png`; `import -window` can return stale frames after actions.
  - The active keyboard layout is Russian, so `xdotool type` emits Cyrillic. For Latin text use `wl-copy` + `xdotool key ctrl+v`.
- **Cloud devbox (`DISPLAY=:99`, `Xvfb` + Mesa `llvmpipe`):**
  - `Xvfb :99` (`1280×1024×24`, `GLX`) and Mesa software OpenGL 4.5 (`llvmpipe`) are preinstalled; no GPU or audio device is present (ALSA warnings in logs are harmless).
  - Launch as a background daemon: `DISPLAY=:99 ./gradlew -Dorg.gradle.java.home=/usr/lib/jvm/java-21-openjdk-amd64 runClient > /tmp/mc_client.log 2>&1` (after `cp ../thebrokenscript.jar run/mods/`).
  - Without a window manager, the window opens centered at `854×480` `(213, 272)`. Resize to full virtual display via `DISPLAY=:99 xdotool windowmove --sync $WIN 0 0 && DISPLAY=:99 xdotool windowsize --sync $WIN 1280 1024`. Set `guiScale:2` in `run/options.txt` (or Video Settings) so `guiScale:0` (Auto) does not choose `4` and cramp `TbsAiConfigScreen`; at `1280×1024` with `guiScale:2`, Screen space is 640×512 (double widget coords for `xdotool`).
  - First launch shows Accessibility onboarding, 3 TBS notices (Photosensitivity, Content Warning, Mark101), and Hardware Performance Notice (`llvmpipe` — toggle `Settings will be: Disabled` to set `fancyRendering=false`). World creation also prompts the vanilla Experimental Settings dialog due to `mod/thebrokenscript:nostalgia_gen`; Superflat loads in ~10s and `/tbsai` commands work in-world.
  - Screenshots: install `scrot` and `x11-utils` (`sudo apt-get install -y scrot x11-utils`) and capture with `DISPLAY=:99 scrot -o /tmp/<name>.png`.
  - Keyboard layout is `us`, so `DISPLAY=:99 xdotool type` emits Latin directly. Avoid `xdotool mousemove --sync` when the pointer may already be at the target coordinates (it stalls waiting for motion); use plain `xdotool mousemove X Y click 1`.

## Agent Workflow & Token Hygiene

- Scope searches to `tbs-ai-integration/src/`; `run/`, `build/`, and `thebrokenscript.jar` are noise.
- Read files under 800 lines in full from line 1 before refactoring so imports are never missed.
- Never echo plaintext keys from `run/config/tbsai-common.toml`.
