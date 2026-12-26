# AGENTS.md

## Repository & Toolchain

- **Layout:** Git root is the repo root; the Gradle project is `tbs-ai-integration/`. Run every `./gradlew` command from there.
- **Java 21:** Project targets Java 21 (`gradle.properties` pins `/opt/jdk-21`; keep it unchanged — use the `local-dev-env` or `cloud-dev-env` skill for host-specific JDK paths and live `runClient` setup).
- **TBS dependency:** `thebrokenscript.jar` (~298 MB, `2.0.5-hotfix+mc1.21.1-build.3850`) lives in the repo root and is git-ignored; `build.gradle` compiles against `../thebrokenscript.jar` and `libs/brokencore.jar` (extracted from it).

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
- `ArchitectureAndHygieneTests` (part of `./gradlew test` / `build`) enforces module import boundaries (`NullContract`, `NullArtifact`, `ChatTurnOrchestrator`, `ConfigDraftSession`), bans `System.out`/`System.err` and `BCConfigs` setters in `src/main`, and checks `en_us.json`/`ru_ru.json` key parity.
- Keep `addModdingDependenciesTo(sourceSets.test)`; unit tests use Minecraft classes such as `CompoundTag`.
- Run `runClient` detached so a foreground shell timeout cannot SIGTERM it; check with `pgrep -f '[d]evlaunch'` instead of `pgrep -af java` (dumps full classpath).

## Architecture

- `TbsAiMod` registers `TbsAiConfig` (`tbsai-common.toml`), `ChatHandler` (chat, tick, death, logout, shutdown events), `/tbsai` commands (`resetmemory`, `memory`, `reload` [perm 2], `test`, `event <id>` [perm 2], `artifact <type> [text]` [perm 2]), and client-only `ClientSetup` (`IConfigScreenFactory` → `TbsAiConfigScreen`).
- `TbsAiConfig` exposes provider/credentials/model, `maxTokens`, `artifactMaxTokens`, event limits (`eventsEnabled`, `eventCooldownMinutes`, `maxEventsPerHour`), artifact limits (`artifactsEnabled`, `artifactCooldownMinutes` [default 5], `maxArtifactsPerHour` [default 10]), `systemPromptOverride`, and `debugLogging`. `temperature` and `eventChance` do not exist; `caveSoundChance` (`30`), `respectNativeResponses` (`true`), `memoryEnabled` (`true`), and `summaryEvery` (`50`) are built-in `DEFAULT_*` constants consumed via `OrchestratorSettings`.
- Chat flow: thin NeoForge `ChatHandler` forwards `ServerChatEvent` (`LOWEST`), `LivingDeathEvent`, `ServerTickEvent.Post`, logout, shutdown, `/tbsai event`, and `/tbsai artifact` into `ChatTurnOrchestrator`, which interacts with Minecraft/TBS solely through `TbsWorldAdapter` (`MinecraftTbsWorldAdapter` in production, in-memory adapter in JUnit). `ChatTurnOrchestrator` owns native priority, in-flight/pending serialization, compact world-state prompts (omitting empty/irrelevant fields such as `effects`, `weather` when clear/underground, `in_cave`/`died_recently` when false, empty hands, and `can_create_artifact` when available), `maxTokens` vs `artifactMaxTokens` turn routing, tick scheduling (4–8s subtle / 10–25s world & popup artifact delays), persisted event/artifact/reputation/death state, failure fallbacks, and typed `EventOutcome`/`ArtifactOutcome` reporting.
- `LlmManager` builds `HttpLlmClient` with `GeminiDialect` for `ProviderType.GEMINI` and `OpenAiDialect` for `CHATGPT`, `GROQ`, `DEEPSEEK`, `NVIDIA_NIM`, and `OPENAI_COMPATIBLE`. Preset providers always use `ProviderType.getDefaultBaseUrl()` and ignore `TbsAiConfig.BASE_URL` (used only when `provider.isCustomBaseUrl()`). Client instances are recreated only on config load/reload and `/tbsai reload`.
- `HttpLlmClient` owns the shared `HttpClient`, per-request `maxTokensOverride` (without sending `temperature`), non-blocking `delayedExecutor` 429/5xx retries, secret redaction, latency measurement, and canonical `testConnection()` probe. `OpenAiDialect` retries once without `response_format` on HTTP 400/422 errors mentioning `response_format`/`json_object`; `GeminiDialect` filters `thought` parts and retries without `thinkingConfig` on HTTP 400/422 mentioning `thinking`.
- `NullContract` and `NullArtifact` are the pure-Java single source of truth (zero MC/TBS/NeoForge/config imports) for the 90-ID event catalog, 18-ID destructive subset, 5-type contextual artifact contract (`sign`, `book`, `actionbar`, `fake_advancement`, `system_popup`), deterministic book ciphering (`encryptBookPages`), canon/glitch phrases, reputation/line bounds, system-prompt generation, and `LlmResponse` parsing/clamping.

## TBS API & Runtime Contracts

- **Verified TBS/BrokenCore FQCNs (check here and `MinecraftTbsWorldAdapter` before running `javap`):** `net.thebrokenscript.brokencore.api.dsl.{ChatUtil, PlayerUtil}`, `net.thebrokenscript.brokencore.api.event.RandomEvent`, `net.thebrokenscript.brokencore.api.registry.BCRegistries`, `net.thebrokenscript.brokencore.api.responses.ChatResponse`, `net.thebrokenscript.brokencore.impl.config.BCConfigs`, `net.thebrokenscript.api.ext.PlayerExt`, `net.thebrokenscript.data.PlayerVariables`, `net.thebrokenscript.util.ReputationEnum`.
- **Random events:** Registered in `BCRegistries.EVENT`; only IDs in `NullContract.getEventCatalog()` may run (never story events). `MinecraftTbsWorldAdapter.runCatalogEvent(...)` always calls `randomEvent.canExecute(level, player, player.position())` before `run(...)`, on the server thread, inside `try/catch(Throwable)`. Event cooldown and rolling 1-hour history persist in `TbsAiMemoryData` NBT.
- **Contextual artifacts:** `MinecraftTbsWorldAdapter.executeArtifact(...)` runs on the server thread inside `try/catch(Throwable)`: `sign` places `Blocks.OAK_SIGN` strictly into air over a sturdy top face (never replacing blocks); `book` creates `DataComponents.WRITTEN_BOOK_CONTENT` (plain or ciphered via `NullContract.encryptBookPages`) into the nearest non-full chest or player inventory; `actionbar` calls `PlayerUtil.setActionBar(...)`; `fake_advancement` sends `chat.type.advancement.{task,goal,challenge}` with `player`/`null` subject and hover tooltip; `system_popup` calls `PlayerUtil.tryShowAlert(player, title, text)` (BrokenCore `OpenAlertPopupPacket` → OS `AlertWindow`, defaulting title to `"window.thebrokenscript.alert.title"`). Artifact cooldown and rolling 1-hour history persist in `TbsAiMemoryData` NBT.
- **Reputation:** TBS stores `PlayerVariables.entityReputation` (`0..100`, default `50`; `BAD < 25`, `NORMAL 25..75`, `GOOD >= 76`). `MinecraftTbsWorldAdapter.applyReputationDelta(...)` updates via `PlayerExt.INSTANCE.getVars(player)` → `setEntityReputation(...)` → `PlayerExt.INSTANCE.syncVars(player)` inside `try/catch(Throwable)`. `ChatTurnOrchestrator` enforces rate limits (4 non-native player messages + 3 min cooldown + `±10` max step) persisted in `TbsAiMemoryData`.
- **Native chat priority:** When `OrchestratorSettings.respectNativeResponses()` (built-in default `true`) and `BCConfigs.INSTANCE.getServer().getChat().getEnableChatResponses()` are true, iterate `BCRegistries.CHAT_RESPONSE` and skip the LLM (and do not advance `messagesSinceRepChange`) on `response.check(msg) && response.shouldExecute(level, player)`. Never call TBS config setters.
- **Cave sounds:** Played via `PlayerUtil.sendSound(player, SoundEvents.AMBIENT_CAVE, 10.0f, 0.0f, SoundSource.MASTER, ...)` to match vanilla TBS Null responses (`HelloResponse`/`CanYouSeeMeResponse`).
- **Secrets:** Never log raw API keys; use `TbsAiConfig.sanitize(text, extraSecrets...)`. Use `TbsAiMod.LOGGER`, never `System.out`.

## GUI Conventions

- `ConfigDraftSession` (widget-free) owns unsaved draft edits, provider switching, `customBaseUrl` preservation, dirty/reset tracking, single-source `TbsAiConfig` bound clamping, unsaved-key redaction, and `(ProviderType, normalizedBaseUrl)`-keyed `ModelScanCache` with in-flight deduplication and stale-provider protection.
- `Minecraft.setScreen(parent)` re-runs `init()`; `TbsAiConfigScreen` and `ModelSelectScreen` bind live widget edits to `ConfigDraftSession` so returning from child screens preserves edits without duplicating state.
- `AbstractSelectionList.clearEntries()` is protected in NeoForge 21.1.x; use `ModelSelectScreen.ModelList.clearModels()`.
- No keybind or command opens the config screen: Mods → TBS AI Integration → Настройки. Model scan can list deprecated/unavailable models; confirm with Test Connection before saving.

## Agent Workflow & Token Hygiene

- Scope searches to `tbs-ai-integration/src/`; `run/`, `build/`, and `thebrokenscript.jar` are noise.
- Read files under 800 lines in full from line 1 before refactoring so imports are never missed.
- Never echo plaintext keys from `run/config/tbsai-common.toml`.
