package org.neo4j.driver.querytracing;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.neo4j.driver.Config;

class TracingTest {

    @TempDir
    Path dir;

    @Test
    void startWritesToTheTraceFile() throws Exception {
        try (var tracing = Tracing.start("ok", dir, null)) {
            tracing.tracer().spanBuilder("hello").startSpan().end();
            assertEquals(dir.resolve("ok.jsonl"), tracing.traceFile().orElseThrow());
        }
        assertTrue(Files.readString(dir.resolve("ok.jsonl")).contains("\"name\":\"hello\""));
    }

    @Test
    void unwritableTraceDirYieldsNoopTracing() throws Exception {
        Path notADirectory = Files.writeString(dir.resolve("file"), "x");
        var tracing = assertDoesNotThrow(() -> Tracing.start("run", notADirectory, null));
        assertNoopTracing(tracing);
    }

    @Test
    void malformedOtlpEndpointYieldsNoopTracing() {
        var tracing = assertDoesNotThrow(() -> Tracing.start("run", dir, "not a url"));
        assertNoopTracing(tracing);
    }

    private static void assertNoopTracing(Tracing tracing) {
        assertTrue(tracing.traceFile().isEmpty());
        assertDoesNotThrow(() -> tracing.tracer().spanBuilder("x").startSpan().end());
        assertNotNull(tracing.observationProvider());
        // the driver must accept the provider of a no-op Tracing
        assertDoesNotThrow(() -> Config.builder().withObservationProvider(tracing.observationProvider()).build());
        assertDoesNotThrow(tracing::close);
        assertDoesNotThrow(tracing::close);
    }

    @Test
    void slowThresholdKeepsOnlyTracesWithASlowQuery() throws Exception {
        try (var tracing = Tracing.start("slow", dir, null, java.time.Duration.ofMillis(100))) {
            var key = io.opentelemetry.api.common.AttributeKey.stringKey("db.query.text");
            long now = System.currentTimeMillis();
            var fast = tracing.tracer().spanBuilder("fast query").setNoParent().setAttribute(key, "RETURN 1").startSpan();
            fast.end();
            var slow = tracing.tracer().spanBuilder("slow query").setNoParent().setAttribute(key, "MATCH (n) RETURN n")
                    .setStartTimestamp(now - 500, java.util.concurrent.TimeUnit.MILLISECONDS).startSpan();
            slow.end();
        }
        var content = Files.readString(dir.resolve("slow.jsonl"));
        assertTrue(content.contains("slow query"));
        assertFalse(content.contains("fast query"));
    }

    @Test
    void nonPositiveThresholdYieldsNoopTracing() {
        var tracing = assertDoesNotThrow(() -> Tracing.start("run", dir, null, java.time.Duration.ZERO));
        assertTrue(tracing.traceFile().isEmpty());
    }

    @Test
    void parsesSlowThresholdFromEnvValue() {
        assertEquals(null, Tracing.parseSlowThreshold(null));
        assertEquals(null, Tracing.parseSlowThreshold("  "));
        assertEquals(java.time.Duration.ofMillis(250), Tracing.parseSlowThreshold("250"));
        var e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> Tracing.parseSlowThreshold("fast"));
        assertTrue(e.getMessage().contains("TRACE_SLOW_MS"));
    }

    @Test
    void rotationLimitsApplyToTheTraceFiles() throws Exception {
        var rotation = new org.neo4j.driver.querytracing.tracing.JsonlSpanExporter.Rotation(1_000, 3);
        try (var tracing = Tracing.start("rot", dir, null, null, rotation)) {
            for (int i = 0; i < 30; i++) {
                tracing.tracer().spanBuilder("span-" + i).startSpan().end();
            }
        }
        try (var files = Files.list(dir)) {
            var names = files.map(f -> f.getFileName().toString()).toList();
            assertTrue(names.size() <= 3, names.toString());
            assertTrue(names.stream().anyMatch(n -> n.endsWith(".jsonl.zip")), names.toString());
        }
    }
}
