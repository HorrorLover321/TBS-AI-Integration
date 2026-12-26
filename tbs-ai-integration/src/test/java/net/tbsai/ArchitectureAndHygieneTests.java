package net.tbsai;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchitectureAndHygieneTests {
    private static final Pattern IMPORT_PATTERN = Pattern.compile("^\\s*import\\s+(?:static\\s+)?([^;\\s]+)\\s*;");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern SYSTEM_STD_STREAM = Pattern.compile("\\bSystem\\.(out|err)\\b");
    private static final Pattern BC_CONFIG_SETTER = Pattern.compile("\\bBCConfigs\\b[^;\\n]*\\.set[A-Z]\\w*\\s*\\(");

    @Test
    void testModuleImportBoundaries() throws IOException {
        Path mainJava = resolveMainDir().resolve("java");

        assertNoForbiddenImports(
                mainJava.resolve("net/tbsai/tbs/NullContract.java"),
                List.of("net.minecraft.", "net.thebrokenscript.", "net.neoforged.", "net.tbsai.config.")
        );
        assertNoForbiddenImports(
                mainJava.resolve("net/tbsai/llm/NullArtifact.java"),
                List.of("net.minecraft.", "net.thebrokenscript.", "net.neoforged.", "net.tbsai.config.")
        );
        assertNoForbiddenImports(
                mainJava.resolve("net/tbsai/event/ChatTurnOrchestrator.java"),
                List.of("net.minecraft.", "net.thebrokenscript.", "net.neoforged.")
        );
        assertNoForbiddenImports(
                mainJava.resolve("net/tbsai/client/ConfigDraftSession.java"),
                List.of("net.minecraft.client.", "net.neoforged.")
        );
    }

    @Test
    void testNoStdoutOrStderrLoggingInMainSources() throws IOException {
        List<String> violations = scanMainJava(SYSTEM_STD_STREAM);
        assertTrue(violations.isEmpty(), "Use TbsAiMod.LOGGER instead of System.out/err: " + violations);
    }

    @Test
    void testNoTbsConfigSettersInMainSources() throws IOException {
        List<String> violations = scanMainJava(BC_CONFIG_SETTER);
        assertTrue(violations.isEmpty(), "Never call TBS BCConfigs setters: " + violations);
    }

    @Test
    void testLocalizationKeyParityAndNonBlankValues() throws IOException {
        Path langDir = resolveMainDir().resolve("resources/assets/tbsai/lang");
        JsonObject en = parseLangFile(langDir.resolve("en_us.json"));
        JsonObject ru = parseLangFile(langDir.resolve("ru_ru.json"));

        Set<String> enKeys = new LinkedHashSet<>(en.keySet());
        Set<String> ruKeys = new LinkedHashSet<>(ru.keySet());
        assertFalse(enKeys.isEmpty(), "en_us.json must not be empty");
        assertEquals(enKeys, ruKeys, "en_us.json and ru_ru.json must contain identical keys");

        for (String key : enKeys) {
            assertNonBlankString("en_us.json", key, en.get(key));
            assertNonBlankString("ru_ru.json", key, ru.get(key));
        }
    }

    private static Path resolveMainDir() {
        Path direct = Path.of("src/main");
        if (Files.isDirectory(direct)) {
            return direct;
        }
        Path nested = Path.of("tbs-ai-integration/src/main");
        if (Files.isDirectory(nested)) {
            return nested;
        }
        throw new IllegalStateException("Could not locate src/main from " + Path.of("").toAbsolutePath());
    }

    private static void assertNoForbiddenImports(Path sourceFile, List<String> forbiddenPrefixes) throws IOException {
        assertTrue(Files.isRegularFile(sourceFile), "Expected source file to exist: " + sourceFile);
        List<String> violations = new ArrayList<>();
        for (String line : Files.readAllLines(sourceFile, StandardCharsets.UTF_8)) {
            Matcher matcher = IMPORT_PATTERN.matcher(line);
            if (!matcher.find()) {
                continue;
            }
            String imported = matcher.group(1);
            for (String prefix : forbiddenPrefixes) {
                if (imported.startsWith(prefix)) {
                    violations.add(imported);
                }
            }
        }
        assertTrue(violations.isEmpty(), sourceFile.getFileName() + " has forbidden imports: " + violations);
    }

    private static List<String> scanMainJava(Pattern pattern) throws IOException {
        Path mainJava = resolveMainDir().resolve("java");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(mainJava)) {
            List<Path> javaFiles = paths
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .sorted()
                    .toList();
            for (Path file : javaFiles) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                String stripped = LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(source).replaceAll("")).replaceAll("");
                Matcher matcher = pattern.matcher(stripped);
                if (matcher.find()) {
                    violations.add(mainJava.relativize(file) + " -> " + matcher.group());
                }
            }
        }
        return violations;
    }

    private static JsonObject parseLangFile(Path path) throws IOException {
        assertTrue(Files.isRegularFile(path), "Missing lang file: " + path);
        JsonElement element = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
        assertTrue(element.isJsonObject(), path.getFileName() + " must be a JSON object");
        return element.getAsJsonObject();
    }

    private static void assertNonBlankString(String fileName, String key, JsonElement value) {
        assertTrue(
                value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString(),
                fileName + " key '" + key + "' must map to a string"
        );
        assertFalse(value.getAsString().isBlank(), fileName + " key '" + key + "' must not be blank");
    }
}
