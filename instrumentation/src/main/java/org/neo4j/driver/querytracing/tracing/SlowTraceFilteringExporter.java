package org.neo4j.driver.querytracing.tracing;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Exports only traces that contain a slow query: a span with {@code db.query.text} lasting at least the threshold.
 *
 * <p>Duration is unknown until a span ends, so spans are buffered per trace until the trace's local root ends. A
 * slow trace is then exported complete (pool waits, Bolt exchanges and all); any other trace is dropped.
 * <ul>
 *   <li>Spans ending after their trace was decided follow the decision. Exception: a slow query span is always
 *       exported, even if the rest of its trace was already dropped (it then arrives without its siblings).
 *   <li>Traces whose root never ends are decided (by whether a slow query was seen) when they exceed
 *       {@code maxAge} or when more than {@code maxPendingTraces} are buffered, and at shutdown.
 * </ul>
 */
public final class SlowTraceFilteringExporter implements SpanExporter {

    private static final AttributeKey<String> QUERY_TEXT = AttributeKey.stringKey("db.query.text");
    private static final int MAX_REMEMBERED_DECISIONS = 10_000;

    private static final class Pending {
        final long firstSeenNanos;
        final List<SpanData> spans = new ArrayList<>();
        boolean hasSlowQuery;

        Pending(long firstSeenNanos) {
            this.firstSeenNanos = firstSeenNanos;
        }
    }

    private final SpanExporter delegate;
    private final long thresholdNanos;
    private final int maxPendingTraces;
    private final long maxAgeNanos;
    private final LongSupplier nanoClock;

    /** Pending traces in first-seen order. */
    private final LinkedHashMap<String, Pending> pending = new LinkedHashMap<>();
    /** traceId -> kept?, for spans that end after their trace was decided. Bounded, oldest forgotten first. */
    private final Map<String, Boolean> decided = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_REMEMBERED_DECISIONS;
        }
    };

    public SlowTraceFilteringExporter(SpanExporter delegate, Duration threshold) {
        this(delegate, threshold, 10_000, Duration.ofSeconds(60), System::nanoTime);
    }

    SlowTraceFilteringExporter(
            SpanExporter delegate, Duration threshold, int maxPendingTraces, Duration maxAge, LongSupplier nanoClock) {
        if (threshold.isZero() || threshold.isNegative()) {
            throw new IllegalArgumentException("Slow-trace threshold must be positive, was " + threshold);
        }
        if (maxPendingTraces < 1) {
            throw new IllegalArgumentException("maxPendingTraces must be at least 1");
        }
        this.delegate = delegate;
        this.thresholdNanos = threshold.toNanos();
        this.maxPendingTraces = maxPendingTraces;
        this.maxAgeNanos = maxAge.toNanos();
        this.nanoClock = nanoClock;
    }

    @Override
    public synchronized CompletableResultCode export(Collection<SpanData> spans) {
        List<SpanData> out = new ArrayList<>();
        for (SpanData span : spans) {
            String traceId = span.getTraceId();
            Boolean kept = decided.get(traceId);
            if (kept != null) {
                if (kept || isSlowQuery(span)) {
                    out.add(span);
                }
                continue;
            }
            Pending p = pending.computeIfAbsent(traceId, id -> new Pending(nanoClock.getAsLong()));
            p.spans.add(span);
            p.hasSlowQuery |= isSlowQuery(span);
            if (isLocalRoot(span)) {
                decide(traceId, out);
            }
        }
        evictOverflowAndStale(out);
        return out.isEmpty() ? CompletableResultCode.ofSuccess() : delegate.export(out);
    }

    private boolean isSlowQuery(SpanData span) {
        return span.getAttributes().get(QUERY_TEXT) != null
                && span.getEndEpochNanos() - span.getStartEpochNanos() >= thresholdNanos;
    }

    private static boolean isLocalRoot(SpanData span) {
        return !span.getParentSpanContext().isValid() || span.getParentSpanContext().isRemote();
    }

    private void decide(String traceId, List<SpanData> out) {
        Pending p = pending.remove(traceId);
        decided.put(traceId, p.hasSlowQuery);
        if (p.hasSlowQuery) {
            out.addAll(p.spans);
        }
    }

    private void evictOverflowAndStale(List<SpanData> out) {
        long now = nanoClock.getAsLong();
        while (!pending.isEmpty()) {
            var eldest = pending.entrySet().iterator().next();
            boolean overflow = pending.size() > maxPendingTraces;
            boolean stale = now - eldest.getValue().firstSeenNanos > maxAgeNanos;
            if (!overflow && !stale) {
                break;
            }
            decide(eldest.getKey(), out);
        }
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public synchronized CompletableResultCode shutdown() {
        List<SpanData> out = new ArrayList<>();
        for (String traceId : new ArrayList<>(pending.keySet())) {
            decide(traceId, out);
        }
        if (!out.isEmpty()) {
            delegate.export(out).join(10, TimeUnit.SECONDS);
        }
        return delegate.shutdown();
    }
}
