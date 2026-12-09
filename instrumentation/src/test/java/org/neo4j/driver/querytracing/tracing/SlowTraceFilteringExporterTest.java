package org.neo4j.driver.querytracing.tracing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SlowTraceFilteringExporterTest {

    private static final Duration THRESHOLD = Duration.ofMillis(100);

    /** Records what reaches the wrapped exporter; unlike InMemorySpanExporter it keeps spans after shutdown. */
    private static final class Capture implements SpanExporter {
        final List<SpanData> spans = new ArrayList<>();

        @Override
        public CompletableResultCode export(Collection<SpanData> batch) {
            spans.addAll(batch);
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }
    }

    private final Capture delegate = new Capture();
    private final AtomicLong nanoClock = new AtomicLong();
    private SlowTraceFilteringExporter filter;
    private SdkTracerProvider provider;
    private Tracer tracer;

    @BeforeEach
    void setUp() {
        newFilter(10_000);
    }

    private void newFilter(int maxPendingTraces) {
        filter = new SlowTraceFilteringExporter(delegate, THRESHOLD, maxPendingTraces, Duration.ofSeconds(60), nanoClock::get);
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(filter)).build();
        tracer = provider.get("test");
    }

    @AfterEach
    void tearDown() {
        provider.close();
    }

    private Span root(String name, long startMs) {
        return tracer.spanBuilder(name).setNoParent().setStartTimestamp(startMs, TimeUnit.MILLISECONDS).startSpan();
    }

    private Span child(String name, Span parent, long startMs, String cypher) {
        var b = tracer.spanBuilder(name)
                .setParent(Context.root().with(parent))
                .setStartTimestamp(startMs, TimeUnit.MILLISECONDS);
        if (cypher != null) {
            b.setAttribute(AttributeKey.stringKey("db.query.text"), cypher);
        }
        return b.startSpan();
    }

    private static void end(Span span, long endMs) {
        span.end(endMs, TimeUnit.MILLISECONDS);
    }

    private List<String> exportedNames() {
        return delegate.spans.stream().map(s -> s.getName()).sorted().toList();
    }

    @Test
    void fastTraceIsDropped() {
        var root = root("session", 0);
        var q = child("transaction run", root, 1, "RETURN 1");
        end(q, 11); // 10 ms
        end(root, 12);
        assertEquals(List.of(), exportedNames());
    }

    @Test
    void slowQueryKeepsTheWholeTrace() {
        var root = root("session", 0);
        var wait = child("connection wait", root, 1, null);
        end(wait, 3);
        var q = child("transaction run", root, 3, "MATCH (n) RETURN n");
        end(q, 303); // 300 ms
        end(root, 304);
        assertEquals(List.of("connection wait", "session", "transaction run"), exportedNames());
    }

    @Test
    void slowRootWithoutSlowQueryIsDropped() {
        var root = root("checkout", 0);
        var q = child("transaction run", root, 1, "RETURN 1");
        end(q, 6);
        end(root, 5_000); // slow request, fast query
        assertEquals(List.of(), exportedNames());
    }

    @Test
    void slowQueryEndingAfterItsRootIsStillExported() {
        var root = root("session", 0);
        var q = child("transaction run", root, 1, "MATCH (n) RETURN n");
        end(root, 2); // root ends first, query not ended yet: trace dropped for now
        end(q, 500); // late slow query
        assertEquals(List.of("transaction run"), exportedNames());
    }

    @Test
    void fastSpanEndingAfterDroppedRootIsDropped() {
        var root = root("session", 0);
        var late = child("bolt exchange", root, 1, null);
        end(root, 2);
        end(late, 3);
        assertEquals(List.of(), exportedNames());
    }

    @Test
    void lateSpanOfKeptTraceIsExported() {
        var root = root("session", 0);
        var q = child("transaction run", root, 1, "MATCH (n) RETURN n");
        var late = child("bolt exchange", root, 1, null);
        end(q, 400);
        end(root, 401);
        end(late, 402);
        assertEquals(List.of("bolt exchange", "session", "transaction run"), exportedNames());
    }

    @Test
    void shutdownFlushesPendingSlowTracesAndDropsPendingFastOnes() {
        var slowRoot = root("slow session", 0);
        end(child("transaction run", slowRoot, 1, "MATCH (n) RETURN n"), 400); // root never ends
        var fastRoot = root("fast session", 0);
        end(child("transaction run", fastRoot, 1, "RETURN 1"), 5);
        filter.shutdown();
        assertEquals(List.of("transaction run"), exportedNames());
    }

    @Test
    void overflowEvictsOldestPendingTraceDecidingBySlowFlag() {
        provider.close();
        newFilter(1);
        var slowRoot = root("slow session", 0); // never ends
        end(child("transaction run", slowRoot, 1, "MATCH (n) RETURN n"), 400);
        var otherRoot = root("other session", 0); // second pending trace evicts the first
        end(child("bolt exchange", otherRoot, 1, null), 2);
        assertEquals(List.of("transaction run"), exportedNames());
    }

    @Test
    void stalePendingTraceIsEvictedOnNextExport() {
        var staleRoot = root("stale session", 0); // never ends
        end(child("transaction run", staleRoot, 1, "MATCH (n) RETURN n"), 400);
        nanoClock.set(Duration.ofSeconds(61).toNanos());
        end(root("another", 0), 1); // any later export triggers eviction
        assertEquals(List.of("transaction run"), exportedNames());
    }

    @Test
    void nonPositiveThresholdIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new SlowTraceFilteringExporter(delegate, Duration.ZERO));
    }
}
