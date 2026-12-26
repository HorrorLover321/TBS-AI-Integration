package net.tbsai.llm;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure-Java representation of an optional delayed contextual artifact emitted by Null
 * alongside a chat turn. Zero Minecraft, NeoForge, TBS, or config dependencies.
 */
public record NullArtifact(
        Type type,
        String title,
        String author,
        String text,
        List<String> lines,
        boolean encrypted,
        String subject,
        String frame
) {
    public enum Type {
        SIGN("sign", false),
        BOOK("book", false),
        ACTIONBAR("actionbar", true),
        FAKE_ADVANCEMENT("fake_advancement", true),
        SYSTEM_POPUP("system_popup", false);

        private final String id;
        private final boolean subtle;

        Type(String id, boolean subtle) {
            this.id = id;
            this.subtle = subtle;
        }

        public String id() {
            return id;
        }

        /**
         * Subtle UI artifacts (actionbar, fake_advancement) trigger 4-8s after the reply;
         * physical/intrusive artifacts (sign, book, system_popup) trigger 10-25s after.
         */
        public boolean isSubtle() {
            return subtle;
        }

        public static Type fromId(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            for (Type value : values()) {
                if (value.id.equals(normalized)) {
                    return value;
                }
            }
            return null;
        }
    }

    public NullArtifact {
        Objects.requireNonNull(type, "type");
        title = title == null ? "" : title;
        author = author == null ? "" : author;
        text = text == null ? "" : text;
        lines = lines == null ? List.of() : List.copyOf(lines);
        subject = subject == null || subject.isBlank() ? "player" : subject;
        frame = frame == null || frame.isBlank() ? "task" : frame;
    }

    public static NullArtifact sign(List<String> lines) {
        return new NullArtifact(Type.SIGN, "", "", "", lines, false, "player", "task");
    }

    public static NullArtifact book(String title, String author, List<String> pages, boolean encrypted) {
        return new NullArtifact(Type.BOOK, title, author, "", pages, encrypted, "player", "task");
    }

    public static NullArtifact actionbar(String text) {
        return new NullArtifact(Type.ACTIONBAR, "", "", text, List.of(), false, "player", "task");
    }

    public static NullArtifact fakeAdvancement(String subject, String title, String description, String frame) {
        return new NullArtifact(Type.FAKE_ADVANCEMENT, title, "", description, List.of(), false, subject, frame);
    }

    public static NullArtifact systemPopup(String title, String text) {
        return new NullArtifact(Type.SYSTEM_POPUP, title, "", text, List.of(), false, "player", "task");
    }
}
