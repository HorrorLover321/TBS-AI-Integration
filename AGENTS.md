# AGENTS.md

## Repository & Toolchain

- **Layout:** Git root is the repo root; the Gradle project is `tbs-ai-integration/`. Run every `./gradlew` command from there.
- **Java 21:** System `/usr/bin/java` is Java 25, so `gradle.properties` pins `org.gradle.java.home=/opt/jdk-21`. Use `java21` (or `/opt/jdk-21/bin/*`) for standalone `java`/`javac`/`javap`.
- **TBS dependency:** `thebrokenscript.jar` (~300 MB) lives in the repo root and is git-ignored; `build.gradle` compiles against `../thebrokenscript.jar` and `libs/brokencore.jar` (extracted from it).

## Developer Commands

Run from `tbs-ai-integration/`:

```bash
./gradlew build            # jar + tests + verifyJarContents (via check)
./gradlew test
./gradlew test --tests "net.tbsai.TbsAiTests.testCatalogHasExact90Events"

# Dev client with TBS
cp ../thebrokenscript.jar run/mods/ && ./gradlew runClient
```

- `verifyJarContents` fails on any `net/thebrokenscript`, `net/minecraft`, or `kotlin` entry in the mod jar; keep `thebrokenscript.jar`, `libs/brokencore.jar`, and `kotlin-stdlib` `compileOnly`.
- Keep `addModdingDependenciesTo(sourceSets.test)`; unit tests use Minecraft classes such as `CompoundTag`.
- Run `runClient` detached (`setsid nohup ./gradlew runClient ... &`); a foreground shell timeout can SIGTERM the client. Check with `pgrep -f '[d]evlaunch'`, never `pgrep -af java` (dumps full classpath).

## Architecture

- `TbsAiMod` registers `TbsAiConfig` (`tbsai-common.toml`), `ChatHandler`/`TickHandler`, `/tbsai` commands (`resetmemory`, `memory`, `reload` [perm 2], `test`, `event <id>` [perm 2]), and client-only `ClientSetup` (`IConfigScreenFactory` → `TbsAiConfigScreen`).
- Chat flow: `ServerChatEvent` (`LOWEST`) → record message in `TbsAiMemoryData` → native TBS check → `LlmManager.getClient().generate(...)` async → `server.execute(...)` schedules delayed reply (`ChatUtil.chat`), bounded reputation update (`TbsReputationManager`), random cave sound (`CAVE_SOUND_CHANCE`), and optional catalog event (`TbsEventsManager`).
- `LlmManager` routes `ProviderType.GEMINI` to `GeminiClient` and `CHATGPT`, `GROQ`, `DEEPSEEK`, `NVIDIA_NIM`, and `OPENAI_COMPATIBLE` to `OpenAiClient`. Preset providers always use `ProviderType.getDefaultBaseUrl()` and ignore `TbsAiConfig.BASE_URL` (used only when `provider.isCustomBaseUrl()`). Client instances are recreated only on config load/reload and `/tbsai reload`.
- `OpenAiClient` retries once without `response_format` on HTTP 400/422 errors mentioning `response_format`/`json_object` (needed for some NVIDIA NIM / custom models).
- `NullLore.buildSystemPrompt(...)` appends `EVENTS_AND_OUTPUT_CONTRACT` to both the built-in persona and `SYSTEM_PROMPT_OVERRIDE`. Keep the 90-ID catalog in `TbsEventsManager.CATALOG` synced with `NullLore`, and keep the 18-destructive-event gate and `"reputation_change"` contract aligned with `LlmResponse` and `TbsReputationManager`.

## TBS API & Runtime Contracts

- **Random events:** Registered in `BCRegistries.EVENT`; only IDs in `TbsEventsManager.CATALOG` may run (never story events). Always call `randomEvent.canExecute(level, player, player.position())` before `run(...)`, on the server thread, inside `try/catch(Throwable)`.
- **Reputation:** TBS stores `PlayerVariables.entityReputation` (`0..100`, default `50`; `BAD < 25`, `NORMAL 25..75`, `GOOD >= 76`). Update via `PlayerExt.INSTANCE.getVars(player)` → `setEntityReputation(...)` → `PlayerExt.INSTANCE.syncVars(player)` inside `try/catch(Throwable)`. `TbsReputationManager` enforces rate limits internally (4 player messages + 3 min cooldown + `±10` max step) and persists cooldown state in `TbsAiMemoryData`.
- **Native chat priority:** When `TbsAiConfig.RESPECT_NATIVE_RESPONSES` and `BCConfigs.INSTANCE.getServer().getChat().getEnableChatResponses()` are true, iterate `BCRegistries.CHAT_RESPONSE` and skip the LLM on `response.check(msg) && response.shouldExecute(level, player)`. Never call TBS config setters.
- **Cave sounds:** Played via `PlayerUtil.sendSound(player, SoundEvents.AMBIENT_CAVE, 10.0f, 0.0f, SoundSource.MASTER, ...)` to match vanilla TBS Null responses (`HelloResponse`/`CanYouSeeMeResponse`).
- **Secrets:** Never log raw API keys; use `TbsAiConfig.sanitize(...)`. Use `TbsAiMod.LOGGER`, never `System.out`.

## GUI Conventions

- `Minecraft.setScreen(parent)` re-runs `init()`; mirror unsaved widget values into working fields (`captureWorkingValues()` in `TbsAiConfigScreen`) so returning from child screens preserves edits.
- `TbsAiConfigScreen` caches scanned models per `ProviderType` (`SESSION_MODEL_CACHE`) and locks `baseUrlBox` for non-custom preset providers while preserving `customBaseUrlValue` for `OPENAI_COMPATIBLE`.
- `AbstractSelectionList.clearEntries()` is protected in NeoForge 21.1.x; use `ModelSelectScreen.ModelList.clearModels()`.
- No keybind or command opens the config screen: Mods → TBS AI Integration → Настройки. Model scan can list deprecated/unavailable models; confirm with Test Connection before saving.

## Live GUI Testing (`runClient`)

- The window is Xwayland on `DISPLAY=:0`, fullscreen 1920×1080 at (0,0). TBS rewrites the title to `err.<o>`; find it by class: `xdotool search --class Minecraft`.
- Check `run/options.txt` before clicking: with `guiScale:2`, Screen space is 960×540, so double widget coordinates for `xdotool`.
- Activate the window first (`xdotool windowactivate <id>` or Alt+Tab), or clicks land in overlapping windows.
- Screenshots: `spectacle -b -o /tmp/<name>.png`; `import -window` can return stale frames after actions.
- The active keyboard layout here is Russian, so `xdotool type` emits Cyrillic. For Latin text use `wl-copy` + `xdotool key ctrl+v`.

## Agent Workflow & Token Hygiene

- Scope searches to `tbs-ai-integration/src/`; `run/`, `build/`, and `thebrokenscript.jar` are noise.
- `TbsAiConfigScreen.java` is ~500 lines; read with `StartLine`/`EndLine` or search before reading.
- Never read or print `temp-API-keys.txt` or echo plaintext keys from `run/config/tbsai-common.toml`.
