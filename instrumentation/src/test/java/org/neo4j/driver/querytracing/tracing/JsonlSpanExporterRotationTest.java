package org.neo4j.driver.querytracing.tracing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.driver.querytracing.tracing.JsonlSpanExporter.Rotation;

class JsonlSpanExporterRotationTest {

    @TempDir
    Path dir;

    /** Exports spans named "span-0".."span-(n-1)" one at a time, so rotation is checked after each. */
    private void export(JsonlSpanExporter exporter, int n) {
        try (var provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build()) {
            var tracer = provider.get("test");
            for (int i = 0; i < n; i++) {
                tracer.spanBuilder("span-" + i).startSpan().end();
            }
        }
    }

    private List<Path> files() throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.sorted().toList();
        }
    }

    private static List<String> lines(Path file) throws IOException {
        if (file.getFileName().toString().endsWith(".zip")) {
            try (var zip = new ZipFile(file.toFile())) {
                var all = new ArrayList<String>();
                for (var e : java.util.Collections.list(zip.entries())) {
                    assertTrue(e.getName().endsWith(".jsonl"), e.getName());
                    all.addAll(new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8).lines().toList());
                }
                return all;
            }
        }
        return Files.readAllLines(file);
    }

    @Test
    void rotatesAndZipsWhenSizeLimitIsReachedWithoutLosingSpans() throws Exception {
        var active = dir.resolve("run.jsonl");
        export(new JsonlSpanExporter(active, new Rotation(1_000, 50)), 10);

        var zips = files().stream().filter(f -> f.toString().endsWith(".jsonl.zip")).toList();
        assertTrue(zips.size() >= 2, "expected several rotated archives, got " + zips);
        assertTrue(zips.stream().allMatch(z -> z.getFileName().toString().startsWith("run.")));
        assertTrue(Files.exists(active));

        var all = new ArrayList<String>();
        for (var f : files()) {
            all.addAll(lines(f));
        }
        assertEquals(10, all.size());
        for (int i = 0; i < 10; i++) {
            int n = i;
            assertTrue(all.stream().anyMatch(l -> l.contains("\"name\":\"span-" + n + "\"")), "missing span-" + n);
        }
    }

    @Test
    void linesAreNeverSplitAcrossFiles() throws Exception {
        export(new JsonlSpanExporter(dir.resolve("run.jsonl"), new Rotation(1_000, 50)), 10);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        for (var f : files()) {
            for (var line : lines(f)) {
                mapper.readTree(line); // throws if a line is cut
            }
        }
    }

    @Test
    void retentionKeepsOnlyTheNewestMaxFiles() throws Exception {
        export(new JsonlSpanExporter(dir.resolve("run.jsonl"), new Rotation(1_000, 3)), 20);
        var files = files();
        assertEquals(3, files.size(), files.toString());
        assertTrue(Files.exists(dir.resolve("run.jsonl")), "active file must survive");
        var newest = new ArrayList<String>();
        for (var f : files) {
            newest.addAll(lines(f));
        }
        assertTrue(newest.stream().anyMatch(l -> l.contains("\"name\":\"span-19\"")), "newest span must be kept");
        assertTrue(newest.stream().noneMatch(l -> l.contains("\"name\":\"span-0\"")), "oldest span must be gone");
    }

    @Test
    void retentionAlsoAppliesAtStartupAcrossRuns() throws Exception {
        for (int i = 0; i < 5; i++) {
            var old = Files.writeString(dir.resolve("old-" + i + ".jsonl"), "{}\n");
            Files.setLastModifiedTime(old, FileTime.from(Instant.parse("2026-01-0" + (i + 1) + "T00:00:00Z")));
        }
        new JsonlSpanExporter(dir.resolve("run.jsonl"), new Rotation(1_000, 3)).shutdown();
        assertEquals(
                List.of("old-3.jsonl", "old-4.jsonl", "run.jsonl"),
                files().stream().map(p -> p.getFileName().toString()).toList());
    }

    @Test
    void activeFileSurvivesEvenWhenMaxFilesIsOne() throws Exception {
        export(new JsonlSpanExporter(dir.resolve("run.jsonl"), new Rotation(1_000, 1)), 10);
        assertEquals(List.of("run.jsonl"), files().stream().map(p -> p.getFileName().toString()).toList());
    }

    @Test
    void ignoresUnrelatedFilesInTheDirectory() throws Exception {
        Files.writeString(dir.resolve("notes.txt"), "keep me");
        export(new JsonlSpanExporter(dir.resolve("run.jsonl"), new Rotation(1_000, 1)), 5);
        assertTrue(Files.exists(dir.resolve("notes.txt")));
    }

    @Test
    void defaultsAre20MbAnd50Files() {
        assertEquals(20L * 1024 * 1024, Rotation.DEFAULT.maxBytes());
        assertEquals(50, Rotation.DEFAULT.maxFiles());
    }

    @Test
    void parsesRotationFromEnvValues() {
        assertEquals(Rotation.DEFAULT, Rotation.parse(null, " "));
        assertEquals(new Rotation(5L * 1024 * 1024, 7), Rotation.parse("5", "7"));
        var e = assertThrows(IllegalArgumentException.class, () -> Rotation.parse("big", null));
        assertTrue(e.getMessage().contains("TRACE_MAX_FILE_MB"));
        e = assertThrows(IllegalArgumentException.class, () -> Rotation.parse(null, "0"));
        assertTrue(e.getMessage().contains("TRACE_MAX_FILES"));
    }

    @Test
    void rejectsNonPositiveLimits() {
        assertThrows(IllegalArgumentException.class, () -> new Rotation(0, 5));
        assertThrows(IllegalArgumentException.class, () -> new Rotation(100, 0));
    }
}
