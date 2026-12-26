package net.tbsai.event;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.tbsai.TbsAiMod;
import net.tbsai.llm.NullArtifact;
import net.tbsai.memory.TbsAiMemoryData;
import net.tbsai.tbs.NullContract;
import net.thebrokenscript.api.ext.PlayerExt;
import net.thebrokenscript.brokencore.api.dsl.ChatUtil;
import net.thebrokenscript.brokencore.api.dsl.PlayerUtil;
import net.thebrokenscript.brokencore.api.event.RandomEvent;
import net.thebrokenscript.brokencore.api.registry.BCRegistries;
import net.thebrokenscript.brokencore.api.responses.ChatResponse;
import net.thebrokenscript.brokencore.impl.config.BCConfigs;
import net.thebrokenscript.data.PlayerVariables;
import net.thebrokenscript.util.ReputationEnum;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Production adapter translating {@link TbsWorldAdapter} calls into NeoForge server
 * and The Broken Script runtime calls inside defensive try/catch blocks.
 */
public final class MinecraftTbsWorldAdapter implements TbsWorldAdapter {
    private static final int MAX_EFFECTS_IN_SNAPSHOT = 6;
    private static final int SIGN_MIN_RADIUS = 2;
    private static final int SIGN_MAX_RADIUS = 6;
    private static final int CHEST_SEARCH_RADIUS = 10;
    private static final int CHEST_SEARCH_VERTICAL = 4;
    private static final String TBS_ALERT_TITLE_KEY = "window.thebrokenscript.alert.title";

    private final MinecraftServer server;

    public MinecraftTbsWorldAdapter(MinecraftServer server) {
        this.server = Objects.requireNonNull(server, "server");
    }

    @Override
    public TbsAiMemoryData getMemory(UUID playerId) {
        return TbsAiMemoryData.get(server, playerId);
    }

    @Override
    public boolean isPlayerActive(UUID playerId) {
        ServerPlayer player = resolvePlayer(playerId);
        return player != null && player.isAlive() && player.connection != null && !player.hasDisconnected();
    }

    @Override
    public long getCurrentGameTime(UUID playerId) {
        ServerPlayer player = resolvePlayer(playerId);
        if (player != null) {
            return player.serverLevel().getGameTime();
        }
        ServerLevel overworld = server.getLevel(Level.OVERWORLD);
        return overworld != null ? overworld.getGameTime() : 0L;
    }

    @Override
    public PlayerWorldSnapshot captureWorldSnapshot(UUID playerId) {
        ServerPlayer player = resolvePlayer(playerId);
        if (player == null) {
            return null;
        }
        ServerLevel level = player.serverLevel();
        BlockPos feetPos = player.blockPosition();
        BlockPos eyePos = BlockPos.containing(player.getX(), player.getEyeY(), player.getZ());

        Holder<Biome> biomeHolder = level.getBiome(feetPos);
        String biomeKey = biomeHolder.unwrapKey()
                .map(ResourceKey::location)
                .map(Object::toString)
                .orElse("unknown");

        int y = feetPos.getY();
        boolean hasSkyLight = level.dimensionType().hasSkyLight();
        int skyLight = hasSkyLight ? level.getBrightness(LightLayer.SKY, eyePos) : 0;
        String lowerBiome = biomeKey.toLowerCase(Locale.ROOT);
        boolean caveBiome = lowerBiome.contains("cave") || lowerBiome.contains("deep_dark");
        boolean inCave = hasSkyLight
                && !level.canSeeSky(eyePos)
                && skyLight == 0
                && (y < 60 || caveBiome);

        int light = Math.max(
                level.getMaxLocalRawBrightness(feetPos),
                level.getMaxLocalRawBrightness(eyePos)
        );

        String weather = null;
        if (hasSkyLight) {
            if (level.isThundering()) {
                weather = "thunder";
            } else if (level.isRaining()) {
                weather = biomeHolder.value().coldEnoughToSnow(feetPos) ? "snow" : "rain";
            } else {
                weather = "clear";
            }
        }

        String mainHand = formatCompactItemId(player.getMainHandItem());
        String offHand = formatCompactItemId(player.getOffhandItem());
        List<String> effects = collectCompactEffects(player);

        TbsAiMemoryData memoryData = getMemory(playerId);
        boolean diedRecently = ChatTurnOrchestrator.isRecentDeath(memoryData, level.getGameTime())
                || hasRecentDeathStat(player);

        return new PlayerWorldSnapshot(
                player.getUUID(),
                player.getName().getString(),
                level.getGameTime(),
                level.getDayTime(),
                level.dimension().location().toString(),
                player.getHealth(),
                player.getFoodData().getFoodLevel(),
                biomeKey,
                readReputationScore(player),
                readReputationTier(player),
                y,
                inCave,
                light,
                weather,
                mainHand,
                offHand,
                effects,
                diedRecently
        );
    }

    @Override
    public boolean hasNativeChatResponse(UUID playerId, String rawText) {
        ServerPlayer player = resolvePlayer(playerId);
        if (player == null) {
            return false;
        }
        try {
            if (!BCConfigs.INSTANCE.getServer().getChat().getEnableChatResponses()) {
                return false;
            }
            ServerLevel level = player.serverLevel();
            for (ChatResponse response : BCRegistries.CHAT_RESPONSE) {
                if (response.check(rawText) && response.shouldExecute(level, player)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            TbsAiMod.LOGGER.warn("Failed checking native TBS chat responses: {}", t.getMessage());
        }
        return false;
    }

    @Override
    public void sendNullChatLine(UUID playerId, String text) {
        ServerPlayer player = resolvePlayer(playerId);
        if (player == null) {
            return;
        }
        Component component = Component.translatable("chat.type.text", Component.literal("Null"), Component.literal(text));
        ChatUtil.chat(player.serverLevel(), component, false);
    }

    @Override
    public void playCaveSound(UUID playerId) {
        ServerPlayer player = resolvePlayer(playerId);
        if (player == null) {
            return;
        }
        try {
            PlayerUtil.sendSound(
                    player,
                    SoundEvents.AMBIENT_CAVE,
                    10.0f,
                    0.0f,
                    SoundSource.MASTER,
                    player.position(),
                    player.level().random.nextLong()
            );
        } catch (Throwable t) {
            TbsAiMod.LOGGER.warn("Failed playing cave sound for {}: {}", player.getName().getString(), t.getMessage());
        }
    }

    @Override
    public Integer applyReputationDelta(UUID playerId, int boundedDelta) {
        ServerPlayer player = resolvePlayer(playerId);
        if (player == null) {
            return null;
        }
        try {
            PlayerVariables vars = PlayerExt.INSTANCE.getVars(player);
            if (vars == null) {
                return null;
            }
            int oldScore = NullContract.clampReputationScore(vars.getEntityReputation());
            int newScore = NullContract.clampReputationScore(oldScore + boundedDelta);
            int appliedDelta = newScore - oldScore;
            if (appliedDelta != 0) {
                vars.setEntityReputation(newScore);
                PlayerExt.INSTANCE.syncVars(player);
            }
            return appliedDelta;
        } catch (Throwable t) {
            TbsAiMod.LOGGER.warn("Failed updating TBS reputation for {}: {}", player.getName().getString(), t.getMessage());
            return null;
        }
    }

    @Override
    public EventOutcome runCatalogEvent(UUID playerId, String normalizedEventId) {
        ServerPlayer player = resolvePlayer(playerId);
        if (player == null) {
            return EventOutcome.FAILED;
        }
        ServerLevel level = player.serverLevel();
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(NullContract.TBS_NAMESPACE, normalizedEventId);
        RandomEvent randomEvent = BCRegistries.EVENT.get(location);
        if (randomEvent == null) {
            TbsAiMod.LOGGER.warn("RandomEvent {} found in catalog but not registered in BCRegistries.EVENT", normalizedEventId);
            return EventOutcome.NOT_REGISTERED;
        }

        Vec3 pos = player.position();
        try {
            if (!randomEvent.canExecute(level, player, pos)) {
                return EventOutcome.CANNOT_EXECUTE;
            }
            randomEvent.run(level, player, pos);
            return EventOutcome.EXECUTED;
        } catch (Throwable t) {
            TbsAiMod.LOGGER.error("Failed to run TBS event {}: {}", normalizedEventId, t.getMessage(), t);
            return EventOutcome.FAILED;
        }
    }

    @Override
    public ArtifactOutcome executeArtifact(UUID playerId, NullArtifact artifact) {
        ServerPlayer player = resolvePlayer(playerId);
        if (player == null || artifact == null) {
            return ArtifactOutcome.FAILED;
        }
        try {
            return switch (artifact.type()) {
                case SIGN -> placeOakSignArtifact(player, artifact);
                case BOOK -> deliverWrittenBookArtifact(player, artifact);
                case ACTIONBAR -> sendActionbarArtifact(player, artifact);
                case FAKE_ADVANCEMENT -> sendFakeAdvancementArtifact(player, artifact);
                case SYSTEM_POPUP -> sendSystemPopupArtifact(player, artifact);
            };
        } catch (Throwable t) {
            TbsAiMod.LOGGER.error("Failed executing artifact {} for {}: {}",
                    artifact.type().id(), player.getName().getString(), t.getMessage(), t);
            return ArtifactOutcome.FAILED;
        }
    }

    private ArtifactOutcome placeOakSignArtifact(ServerPlayer player, NullArtifact artifact) {
        List<String> lines = artifact.lines();
        if (lines.isEmpty()) {
            return ArtifactOutcome.INVALID;
        }
        ServerLevel level = player.serverLevel();
        BlockPos playerPos = player.blockPosition();
        Vec3 look = player.getLookAngle();
        double lookX = look.x;
        double lookZ = look.z;

        List<BlockPos> candidates = new ArrayList<>();
        for (int dx = -SIGN_MAX_RADIUS; dx <= SIGN_MAX_RADIUS; dx++) {
            for (int dz = -SIGN_MAX_RADIUS; dz <= SIGN_MAX_RADIUS; dz++) {
                int distSq = dx * dx + dz * dz;
                if (distSq < SIGN_MIN_RADIUS * SIGN_MIN_RADIUS || distSq > SIGN_MAX_RADIUS * SIGN_MAX_RADIUS) {
                    continue;
                }
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos candidate = playerPos.offset(dx, dy, dz);
                    if (isValidSignSpot(level, candidate, playerPos)) {
                        candidates.add(candidate);
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            return ArtifactOutcome.CANNOT_EXECUTE;
        }

        // Prefer spots behind or beside the player's view direction, then closer spots
        candidates.sort(Comparator.comparingDouble(pos -> {
            double rx = pos.getX() - playerPos.getX();
            double rz = pos.getZ() - playerPos.getZ();
            double len = Math.max(1.0, Math.sqrt(rx * rx + rz * rz));
            double dot = (rx * lookX + rz * lookZ) / len; // -1 behind player, +1 in front
            return dot * 4.0 + len * 0.25 + Math.abs(pos.getY() - playerPos.getY()) * 0.5;
        }));

        int poolSize = Math.min(5, candidates.size());
        BlockPos chosen = candidates.get(level.random.nextInt(poolSize));

        double dx = player.getX() - (chosen.getX() + 0.5);
        double dz = player.getZ() - (chosen.getZ() + 0.5);
        float yawToPlayer = (float) Math.toDegrees(Math.atan2(-dx, dz));
        int rotation = RotationSegment.convertToSegment(yawToPlayer);

        BlockState signState = Blocks.OAK_SIGN.defaultBlockState().setValue(StandingSignBlock.ROTATION, rotation);
        if (!level.setBlock(chosen, signState, Block.UPDATE_ALL)) {
            return ArtifactOutcome.FAILED;
        }

        BlockEntity blockEntity = level.getBlockEntity(chosen);
        if (blockEntity instanceof SignBlockEntity signEntity) {
            signEntity.updateText(signText -> {
                SignText updated = signText;
                for (int i = 0; i < NullContract.SIGN_MAX_LINES; i++) {
                    String line = i < lines.size() ? lines.get(i) : "";
                    updated = updated.setMessage(i, Component.literal(line));
                }
                return updated;
            }, true);
            signEntity.setChanged();
            level.sendBlockUpdated(chosen, signState, signState, Block.UPDATE_ALL);
        }
        return ArtifactOutcome.EXECUTED;
    }

    private static boolean isValidSignSpot(ServerLevel level, BlockPos pos, BlockPos playerPos) {
        if (pos.equals(playerPos) || pos.equals(playerPos.above())) {
            return false;
        }
        if (!level.isLoaded(pos) || !level.isInWorldBounds(pos)) {
            return false;
        }
        // Strict no-replacement guarantee: only place into pure air over a sturdy solid top face
        if (!level.getBlockState(pos).isAir()) {
            return false;
        }
        BlockPos below = pos.below();
        return level.getBlockState(below).isFaceSturdy(level, below, Direction.UP);
    }

    private ArtifactOutcome deliverWrittenBookArtifact(ServerPlayer player, NullArtifact artifact) {
        List<String> rawPages = artifact.lines();
        if (rawPages.isEmpty()) {
            return ArtifactOutcome.INVALID;
        }

        ServerLevel level = player.serverLevel();
        List<String> preparedPages = artifact.encrypted()
                ? NullContract.encryptBookPages(rawPages, level.getGameTime() ^ player.getUUID().getLeastSignificantBits())
                : rawPages;
        if (preparedPages.isEmpty()) {
            return ArtifactOutcome.INVALID;
        }

        List<Filterable<Component>> bookPages = new ArrayList<>(preparedPages.size());
        for (String page : preparedPages) {
            bookPages.add(Filterable.passThrough(renderBookPageComponent(page)));
        }

        String title = artifact.title().isBlank() ? "null" : artifact.title();
        String author = artifact.author().isBlank() ? "Null" : artifact.author();
        WrittenBookContent content = new WrittenBookContent(
                Filterable.passThrough(title),
                author,
                0,
                bookPages,
                true
        );

        ItemStack bookStack = new ItemStack(Items.WRITTEN_BOOK, 1);
        bookStack.set(DataComponents.WRITTEN_BOOK_CONTENT, content);

        Container nearestChest = findNearestNonFullChest(level, player.blockPosition());
        boolean hasInventoryRoom = player.getInventory().getFreeSlot() != -1;

        // Prefer a nearby non-full chest (70% chance when inventory also has room, 100% if inventory is full)
        if (nearestChest != null && (!hasInventoryRoom || level.random.nextInt(100) < 70)) {
            if (insertIntoRandomEmptySlot(nearestChest, bookStack, level.random)) {
                return ArtifactOutcome.EXECUTED;
            }
        }

        if (hasInventoryRoom && player.getInventory().add(bookStack)) {
            return ArtifactOutcome.EXECUTED;
        }
        if (nearestChest != null && insertIntoRandomEmptySlot(nearestChest, bookStack, level.random)) {
            return ArtifactOutcome.EXECUTED;
        }
        return ArtifactOutcome.CANNOT_EXECUTE;
    }

    private static Component renderBookPageComponent(String page) {
        if (!page.contains(NullContract.OBF_START)) {
            return Component.literal(page);
        }
        MutableComponent root = Component.empty();
        int idx = 0;
        while (idx < page.length()) {
            int start = page.indexOf(NullContract.OBF_START, idx);
            if (start < 0) {
                root.append(Component.literal(page.substring(idx)));
                break;
            }
            if (start > idx) {
                root.append(Component.literal(page.substring(idx, start)));
            }
            int contentStart = start + NullContract.OBF_START.length();
            int end = page.indexOf(NullContract.OBF_END, contentStart);
            if (end < 0) {
                root.append(Component.literal(page.substring(contentStart)).withStyle(ChatFormatting.OBFUSCATED));
                break;
            }
            root.append(Component.literal(page.substring(contentStart, end)).withStyle(ChatFormatting.OBFUSCATED));
            idx = end + NullContract.OBF_END.length();
        }
        return root;
    }

    private static Container findNearestNonFullChest(ServerLevel level, BlockPos origin) {
        int minChunkX = (origin.getX() - CHEST_SEARCH_RADIUS) >> 4;
        int maxChunkX = (origin.getX() + CHEST_SEARCH_RADIUS) >> 4;
        int minChunkZ = (origin.getZ() - CHEST_SEARCH_RADIUS) >> 4;
        int maxChunkZ = (origin.getZ() + CHEST_SEARCH_RADIUS) >> 4;
        double maxDistSq = (double) CHEST_SEARCH_RADIUS * CHEST_SEARCH_RADIUS;

        Container bestContainer = null;
        double bestDistSq = Double.MAX_VALUE;

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (!(be instanceof ChestBlockEntity chestEntity)) {
                        continue;
                    }
                    BlockPos pos = be.getBlockPos();
                    if (Math.abs(pos.getY() - origin.getY()) > CHEST_SEARCH_VERTICAL) {
                        continue;
                    }
                    double distSq = pos.distSqr(origin);
                    if (distSq > maxDistSq || distSq >= bestDistSq) {
                        continue;
                    }
                    Container container = resolveChestContainer(level, pos, chestEntity);
                    if (container != null && hasEmptySlot(container)) {
                        bestDistSq = distSq;
                        bestContainer = container;
                    }
                }
            }
        }
        return bestContainer;
    }

    private static Container resolveChestContainer(ServerLevel level, BlockPos pos, ChestBlockEntity fallback) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock chestBlock) {
            Container combined = ChestBlock.getContainer(chestBlock, state, level, pos, true);
            if (combined != null) {
                return combined;
            }
        }
        return fallback;
    }

    private static boolean hasEmptySlot(Container container) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (container.getItem(i).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean insertIntoRandomEmptySlot(Container container, ItemStack stack, RandomSource random) {
        List<Integer> emptySlots = new ArrayList<>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (container.getItem(i).isEmpty()) {
                emptySlots.add(i);
            }
        }
        if (emptySlots.isEmpty()) {
            return false;
        }
        int slot = emptySlots.get(random.nextInt(emptySlots.size()));
        container.setItem(slot, stack);
        container.setChanged();
        return true;
    }

    private ArtifactOutcome sendActionbarArtifact(ServerPlayer player, NullArtifact artifact) {
        if (artifact.text().isBlank()) {
            return ArtifactOutcome.INVALID;
        }
        Component subtle = Component.literal(artifact.text()).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC);
        PlayerUtil.setActionBar(player, subtle);
        return ArtifactOutcome.EXECUTED;
    }

    private ArtifactOutcome sendFakeAdvancementArtifact(ServerPlayer player, NullArtifact artifact) {
        if (artifact.title().isBlank()) {
            return ArtifactOutcome.INVALID;
        }
        String frame = artifact.frame();
        ChatFormatting color = "challenge".equals(frame) ? ChatFormatting.DARK_PURPLE : ChatFormatting.GREEN;
        String translationKey = switch (frame) {
            case "challenge" -> "chat.type.advancement.challenge";
            case "goal" -> "chat.type.advancement.goal";
            default -> "chat.type.advancement.task";
        };

        MutableComponent hover = Component.literal(artifact.title()).withStyle(color);
        if (!artifact.text().isBlank()) {
            hover.append(Component.literal("\n")).append(Component.literal(artifact.text()).withStyle(color));
        }

        Component bracketedTitle = ComponentUtils.wrapInSquareBrackets(Component.literal(artifact.title()))
                .withStyle(style -> style
                        .withColor(color)
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover)));

        Component subject = "null".equalsIgnoreCase(artifact.subject())
                ? Component.literal("Null")
                : player.getDisplayName();

        Component announcement = Component.translatable(translationKey, subject, bracketedTitle);
        player.sendSystemMessage(announcement);
        return ArtifactOutcome.EXECUTED;
    }

    private ArtifactOutcome sendSystemPopupArtifact(ServerPlayer player, NullArtifact artifact) {
        if (artifact.text().isBlank()) {
            return ArtifactOutcome.INVALID;
        }
        String title = artifact.title().isBlank() ? TBS_ALERT_TITLE_KEY : artifact.title();
        PlayerUtil.tryShowAlert(player, title, artifact.text());
        return ArtifactOutcome.EXECUTED;
    }

    @Override
    public void executeOnServerThread(Runnable task) {
        server.execute(task);
    }

    private ServerPlayer resolvePlayer(UUID playerId) {
        if (playerId == null || server.getPlayerList() == null) {
            return null;
        }
        return server.getPlayerList().getPlayer(playerId);
    }

    private static String formatCompactItemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return compactResourceId(id);
    }

    private static List<String> collectCompactEffects(ServerPlayer player) {
        List<String> effects = new ArrayList<>();
        for (MobEffectInstance instance : player.getActiveEffects()) {
            ResourceLocation id = BuiltInRegistries.MOB_EFFECT.getKey(instance.getEffect().value());
            String compact = compactResourceId(id);
            if (compact != null) {
                if (instance.getAmplifier() > 0) {
                    compact = compact + "_" + (instance.getAmplifier() + 1);
                }
                effects.add(compact);
                if (effects.size() >= MAX_EFFECTS_IN_SNAPSHOT) {
                    break;
                }
            }
        }
        return effects;
    }

    private static String compactResourceId(ResourceLocation id) {
        if (id == null) {
            return null;
        }
        return "minecraft".equals(id.getNamespace()) ? id.getPath() : id.toString();
    }

    private static boolean hasRecentDeathStat(ServerPlayer player) {
        try {
            int deaths = player.getStats().getValue(Stats.CUSTOM.get(Stats.DEATHS));
            if (deaths <= 0) {
                return false;
            }
            int ticksSinceDeath = player.getStats().getValue(Stats.CUSTOM.get(Stats.TIME_SINCE_DEATH));
            return ticksSinceDeath >= 0 && ticksSinceDeath <= NullContract.RECENT_DEATH_WINDOW_TICKS;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int readReputationScore(ServerPlayer player) {
        try {
            PlayerVariables vars = PlayerExt.INSTANCE.getVars(player);
            if (vars != null) {
                return NullContract.clampReputationScore(vars.getEntityReputation());
            }
        } catch (Throwable ignored) {
        }
        return NullContract.REPUTATION_DEFAULT_SCORE;
    }

    private static String readReputationTier(ServerPlayer player) {
        try {
            ReputationEnum rep = PlayerExt.INSTANCE.getReputation(player);
            if (rep != null) {
                return rep.name();
            }
        } catch (Throwable ignored) {
        }
        return "NORMAL";
    }
}
