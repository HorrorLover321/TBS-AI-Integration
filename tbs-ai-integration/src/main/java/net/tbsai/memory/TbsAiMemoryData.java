package net.tbsai.memory;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

public class TbsAiMemoryData extends SavedData {
    public static final int MAX_ENTRIES = 1000;
    public static final long ROLLING_HOUR_TICKS = 72000L;

    private final List<MemoryEntry> entries = new ArrayList<>();
    private final List<String> recentEvents = new ArrayList<>();
    private final Deque<Long> eventHistory1h = new ArrayDeque<>();
    private final Deque<Long> artifactHistory1h = new ArrayDeque<>();
    private String summary = "";
    private int entriesSinceLastSummary = 0;
    private long lastRepChangeGameTime = -1L;
    private int messagesSinceRepChange = 0;
    private long lastEventGameTime = -1L;
    private long lastArtifactGameTime = -1L;
    private String lastArtifactType = "";
    private long lastDeathGameTime = -1L;

    public TbsAiMemoryData() {
    }

    public static SavedData.Factory<TbsAiMemoryData> factory() {
        return new SavedData.Factory<>(
                TbsAiMemoryData::new,
                TbsAiMemoryData::load
        );
    }

    public static TbsAiMemoryData get(MinecraftServer server, UUID playerUuid) {
        if (server == null || playerUuid == null) {
            return new TbsAiMemoryData();
        }
        ServerLevel overworld = server.getLevel(Level.OVERWORLD);
        if (overworld == null) {
            return new TbsAiMemoryData();
        }
        String dataKey = "tbsai_memory_" + playerUuid;
        return overworld.getDataStorage().computeIfAbsent(factory(), dataKey);
    }

    public synchronized void addEntry(String role, String text, long gameTime) {
        addEntry(role, text, gameTime, "player".equals(role));
    }

    public synchronized void addEntry(String role, String text, long gameTime, boolean countForReputation) {
        entries.add(new MemoryEntry(role, text, gameTime));
        entriesSinceLastSummary++;
        if (countForReputation) {
            messagesSinceRepChange++;
        }
        pruneOldEntries();
        setDirty();
    }

    public synchronized void incrementMessagesSinceRepChange() {
        messagesSinceRepChange++;
        setDirty();
    }

    public synchronized List<MemoryEntry> getRecentEntries(int count) {
        if (entries.isEmpty() || count <= 0) {
            return Collections.emptyList();
        }
        int fromIndex = Math.max(0, entries.size() - count);
        return new ArrayList<>(entries.subList(fromIndex, entries.size()));
    }

    public synchronized int getEntryCount() {
        return entries.size();
    }

    public synchronized String getSummary() {
        return summary;
    }

    public synchronized void setSummary(String summary) {
        setSummary(summary, this.entriesSinceLastSummary);
    }

    public synchronized void setSummary(String summary, int consumedEntries) {
        this.summary = summary != null ? summary : "";
        int decrement = Math.max(0, consumedEntries);
        this.entriesSinceLastSummary = Math.max(0, this.entriesSinceLastSummary - decrement);
        pruneOldEntries();
        setDirty();
    }

    public synchronized int getEntriesSinceLastSummary() {
        return entriesSinceLastSummary;
    }

    public synchronized void setEntriesSinceLastSummary(int count) {
        this.entriesSinceLastSummary = Math.max(0, count);
        setDirty();
    }

    public synchronized List<String> getRecentEvents() {
        return new ArrayList<>(recentEvents);
    }

    public synchronized void addRecentEvent(String eventId) {
        if (eventId != null && !eventId.isBlank()) {
            recentEvents.add(eventId);
            while (recentEvents.size() > 5) {
                recentEvents.remove(0);
            }
            setDirty();
        }
    }

    public synchronized void recordEventExecution(String eventId, long gameTime, boolean trackRateLimits) {
        addRecentEvent(eventId);
        if (trackRateLimits) {
            pruneHistoryLocked(eventHistory1h, gameTime - ROLLING_HOUR_TICKS, gameTime);
            this.lastEventGameTime = gameTime;
            this.eventHistory1h.addLast(gameTime);
            setDirty();
        }
    }

    public synchronized long getLastEventGameTime() {
        return lastEventGameTime;
    }

    public synchronized List<Long> getEventHistory1h() {
        return new ArrayList<>(eventHistory1h);
    }

    public synchronized int countEventsInRollingHour(long currentGameTime) {
        if (pruneHistoryLocked(eventHistory1h, currentGameTime - ROLLING_HOUR_TICKS, currentGameTime)) {
            setDirty();
        }
        return eventHistory1h.size();
    }

    public synchronized int countEventsSince(long cutoffGameTime) {
        long upperBound = cutoffGameTime <= Long.MAX_VALUE - ROLLING_HOUR_TICKS
                ? cutoffGameTime + ROLLING_HOUR_TICKS
                : Long.MAX_VALUE;
        if (pruneHistoryLocked(eventHistory1h, cutoffGameTime, upperBound)) {
            setDirty();
        }
        return eventHistory1h.size();
    }

    public synchronized void recordArtifactExecution(String artifactType, long gameTime, boolean trackRateLimits) {
        if (artifactType != null && !artifactType.isBlank()) {
            this.lastArtifactType = artifactType;
            setDirty();
        }
        if (trackRateLimits) {
            pruneHistoryLocked(artifactHistory1h, gameTime - ROLLING_HOUR_TICKS, gameTime);
            this.lastArtifactGameTime = gameTime;
            this.artifactHistory1h.addLast(gameTime);
            setDirty();
        }
    }

    public synchronized long getLastArtifactGameTime() {
        return lastArtifactGameTime;
    }

    public synchronized String getLastArtifactType() {
        return lastArtifactType.isBlank() ? "none" : lastArtifactType;
    }

    public synchronized List<Long> getArtifactHistory1h() {
        return new ArrayList<>(artifactHistory1h);
    }

    public synchronized int countArtifactsInRollingHour(long currentGameTime) {
        if (pruneHistoryLocked(artifactHistory1h, currentGameTime - ROLLING_HOUR_TICKS, currentGameTime)) {
            setDirty();
        }
        return artifactHistory1h.size();
    }

    public synchronized void markPlayerDied(long gameTime) {
        this.lastDeathGameTime = gameTime;
        setDirty();
    }

    public synchronized long getLastDeathGameTime() {
        return lastDeathGameTime;
    }

    private static boolean pruneHistoryLocked(Deque<Long> history, long cutoffGameTime, long currentGameTime) {
        return history.removeIf(ts -> ts < cutoffGameTime || ts > currentGameTime);
    }

    public synchronized String getLastEvent() {
        if (recentEvents.isEmpty()) {
            return "none";
        }
        return recentEvents.get(recentEvents.size() - 1);
    }

    public synchronized long getLastRepChangeGameTime() {
        return lastRepChangeGameTime;
    }

    public synchronized int getMessagesSinceRepChange() {
        return messagesSinceRepChange;
    }

    public synchronized void markReputationChanged(long gameTime) {
        this.lastRepChangeGameTime = gameTime;
        this.messagesSinceRepChange = 0;
        setDirty();
    }

    public synchronized void clear() {
        entries.clear();
        recentEvents.clear();
        eventHistory1h.clear();
        artifactHistory1h.clear();
        summary = "";
        entriesSinceLastSummary = 0;
        lastRepChangeGameTime = -1L;
        messagesSinceRepChange = 0;
        lastEventGameTime = -1L;
        lastArtifactGameTime = -1L;
        lastArtifactType = "";
        lastDeathGameTime = -1L;
        setDirty();
    }

    public synchronized void pruneOldEntries() {
        while (entries.size() > MAX_ENTRIES) {
            entries.remove(0);
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        synchronized (this) {
            for (MemoryEntry entry : entries) {
                list.add(entry.toNbt());
            }
            tag.put("entries", list);
            tag.putString("summary", summary);
            tag.putInt("sinceSummary", entriesSinceLastSummary);
            tag.putLong("lastRepChangeTime", lastRepChangeGameTime);
            tag.putInt("msgsSinceRepChange", messagesSinceRepChange);
            tag.putLong("lastEventTime", lastEventGameTime);
            tag.putLong("lastArtifactTime", lastArtifactGameTime);
            tag.putString("lastArtifactType", lastArtifactType);
            tag.putLong("lastDeathTime", lastDeathGameTime);

            tag.putLongArray("eventHistory1h", toLongArray(eventHistory1h));
            tag.putLongArray("artifactHistory1h", toLongArray(artifactHistory1h));

            ListTag eventsTag = new ListTag();
            for (String ev : recentEvents) {
                eventsTag.add(StringTag.valueOf(ev));
            }
            tag.put("recentEvents", eventsTag);
        }
        return tag;
    }

    private static long[] toLongArray(Deque<Long> values) {
        long[] array = new long[values.size()];
        int idx = 0;
        for (Long ts : values) {
            array[idx++] = ts;
        }
        return array;
    }

    public static TbsAiMemoryData load(CompoundTag tag, HolderLookup.Provider registries) {
        TbsAiMemoryData data = new TbsAiMemoryData();
        ListTag list = tag.getList("entries", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entryTag = list.getCompound(i);
            data.entries.add(MemoryEntry.fromNbt(entryTag));
        }
        data.summary = tag.getString("summary");
        data.entriesSinceLastSummary = Math.max(0, tag.getInt("sinceSummary"));
        data.lastRepChangeGameTime = tag.contains("lastRepChangeTime", Tag.TAG_LONG)
                ? tag.getLong("lastRepChangeTime")
                : -1L;
        data.messagesSinceRepChange = Math.max(0, tag.getInt("msgsSinceRepChange"));
        data.lastEventGameTime = tag.contains("lastEventTime", Tag.TAG_LONG)
                ? tag.getLong("lastEventTime")
                : -1L;
        data.lastArtifactGameTime = tag.contains("lastArtifactTime", Tag.TAG_LONG)
                ? tag.getLong("lastArtifactTime")
                : -1L;
        data.lastArtifactType = tag.getString("lastArtifactType");
        data.lastDeathGameTime = tag.contains("lastDeathTime", Tag.TAG_LONG)
                ? tag.getLong("lastDeathTime")
                : -1L;
        if (tag.contains("eventHistory1h", Tag.TAG_LONG_ARRAY)) {
            for (long ts : tag.getLongArray("eventHistory1h")) {
                data.eventHistory1h.addLast(ts);
            }
        }
        if (tag.contains("artifactHistory1h", Tag.TAG_LONG_ARRAY)) {
            for (long ts : tag.getLongArray("artifactHistory1h")) {
                data.artifactHistory1h.addLast(ts);
            }
        }

        ListTag eventsTag = tag.getList("recentEvents", Tag.TAG_STRING);
        for (int i = 0; i < eventsTag.size(); i++) {
            data.recentEvents.add(eventsTag.getString(i));
        }
        return data;
    }
}
