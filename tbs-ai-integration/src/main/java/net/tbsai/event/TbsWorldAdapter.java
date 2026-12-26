package net.tbsai.event;

import net.tbsai.llm.NullArtifact;
import net.tbsai.memory.TbsAiMemoryData;

import java.util.UUID;

/**
 * Narrow seam separating {@link ChatTurnOrchestrator} from Minecraft Server and The Broken Script runtime calls.
 * Two real adapters: {@link MinecraftTbsWorldAdapter} in production and an in-memory adapter in JUnit tests.
 */
public interface TbsWorldAdapter {

    TbsAiMemoryData getMemory(UUID playerId);

    boolean isPlayerActive(UUID playerId);

    long getCurrentGameTime(UUID playerId);

    PlayerWorldSnapshot captureWorldSnapshot(UUID playerId);

    boolean hasNativeChatResponse(UUID playerId, String rawText);

    void sendNullChatLine(UUID playerId, String text);

    void playCaveSound(UUID playerId);

    /**
     * Applies a bounded reputation delta to the player in TBS and syncs vars.
     *
     * @return the actual applied delta (may be 0 if already clamped at 0 or 100),
     *         or {@code null} if TBS player variables were unavailable or threw an exception.
     */
    Integer applyReputationDelta(UUID playerId, int boundedDelta);

    /**
     * Executes a catalog-validated random event on the server thread.
     * Returns EXECUTED, NOT_REGISTERED, CANNOT_EXECUTE, or FAILED.
     */
    EventOutcome runCatalogEvent(UUID playerId, String normalizedEventId);

    /**
     * Executes a validated contextual artifact (sign, book, actionbar, fake_advancement, system_popup)
     * on the server thread.
     */
    ArtifactOutcome executeArtifact(UUID playerId, NullArtifact artifact);

    void executeOnServerThread(Runnable task);
}
