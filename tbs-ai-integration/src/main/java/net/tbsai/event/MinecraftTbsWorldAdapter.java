package net.tbsai.event;

import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.phys.Vec3;
import net.tbsai.TbsAiMod;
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

import java.util.Objects;
import java.util.UUID;

/**
 * Production adapter translating {@link TbsWorldAdapter} calls into NeoForge server
 * and The Broken Script runtime calls inside defensive try/catch blocks.
 */
public final class MinecraftTbsWorldAdapter implements TbsWorldAdapter {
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
        Holder<Biome> biomeHolder = level.getBiome(player.blockPosition());
        String biomeKey = biomeHolder.unwrapKey()
                .map(ResourceKey::location)
                .map(Object::toString)
                .orElse("unknown");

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
                readReputationTier(player)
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
    public void executeOnServerThread(Runnable task) {
        server.execute(task);
    }

    private ServerPlayer resolvePlayer(UUID playerId) {
        if (playerId == null || server.getPlayerList() == null) {
            return null;
        }
        return server.getPlayerList().getPlayer(playerId);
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
