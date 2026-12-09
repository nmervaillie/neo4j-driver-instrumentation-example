package org.neo4j.driver.querytracing.tracing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JsonlSpanExporterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path dir;

    private List<JsonNode> run(Path file, java.util.function.Consumer<Tracer> body) throws Exception {
        var exporter = new JsonlSpanExporter(file);
        try (var provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build()) {
            body.accept(provider.get("test"));
            provider.forceFlush().join(5, java.util.concurrent.TimeUnit.SECONDS);
        }
        exporter.shutdown();
        return Files.readAllLines(file).stream()
                .map(l -> {
                    try {
                        return MAPPER.readTree(l);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
                .toList();
    }

    @Test
    void writesOneLinePerSpanWithAllFields() throws Exception {
        var lines = run(dir.resolve("a.jsonl"), t -> {
            Span s = t.spanBuilder("q").startSpan();
            s.setAttribute(AttributeKey.stringKey("db.query.text"), "RETURN 1");
            s.end();
            t.spanBuilder("q2").startSpan().end();
        });
        assertEquals(2, lines.size());
        var n = lines.get(0);
        for (var key : List.of("traceId", "spanId", "parentSpanId", "name", "startEpochNanos", "endEpochNanos",
                "durationNanos", "status", "statusMessage", "attributes")) {
            assertTrue(n.has(key), "missing " + key);
        }
        assertEquals("q", n.get("name").asText());
        assertEquals("RETURN 1", n.get("attributes").get("db.query.text").asText());
        assertEquals(n.get("endEpochNanos").asLong() - n.get("startEpochNanos").asLong(),
                n.get("durationNanos").asLong());
    }

    @Test
    void rootSpanHasNullParent() throws Exception {
        var lines = run(dir.resolve("b.jsonl"), t -> t.spanBuilder("root").startSpan().end());
        assertTrue(lines.get(0).get("parentSpanId").isNull());
    }

    @Test
    void childSpanHasParentId() throws Exception {
        var lines = run(dir.resolve("c.jsonl"), t -> {
            Span p = t.spanBuilder("p").startSpan();
            t.spanBuilder("c").setParent(Context.current().with(p)).startSpan().end();
            p.end();
        });
        var child = lines.stream().filter(l -> l.get("name").asText().equals("c")).findFirst().orElseThrow();
        var parent = lines.stream().filter(l -> l.get("name").asText().equals("p")).findFirst().orElseThrow();
        assertEquals(parent.get("spanId").asText(), child.get("parentSpanId").asText());
    }

    @Test
    void errorStatusIsRecorded() throws Exception {
        var lines = run(dir.resolve("d.jsonl"), t -> {
            Span s = t.spanBuilder("bad").startSpan();
            s.setStatus(StatusCode.ERROR, "boom");
            s.end();
        });
        assertEquals("ERROR", lines.get(0).get("status").asText());
        assertEquals("boom", lines.get(0).get("statusMessage").asText());
    }

    @Test
    void createsMissingParentDirectories() throws Exception {
        var file = dir.resolve("x/y/e.jsonl");
        run(file, t -> t.spanBuilder("s").startSpan().end());
        assertTrue(Files.exists(file));
    }
}
