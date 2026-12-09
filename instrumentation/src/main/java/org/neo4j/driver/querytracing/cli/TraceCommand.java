package org.neo4j.driver.querytracing.cli;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

@Command(name = "trace", description = "Show one trace as a span tree with timings.")
final class TraceCommand implements Callable<Integer> {

    @ParentCommand
    TraceCli parent;

    @Parameters(index = "0", description = "Trace id (a unique prefix is enough).")
    String traceId;

    @Override
    public Integer call() {
        var spans = parent.loadStore().spans().stream()
                .filter(s -> s.traceId().startsWith(traceId))
                .toList();
        if (spans.isEmpty()) {
            throw new CliException("Trace not found: " + traceId);
        }
        var ids = spans.stream().map(SpanRecord::traceId).distinct().toList();
        if (ids.size() > 1) {
            throw new CliException("Trace id prefix is ambiguous: " + String.join(", ", ids));
        }
        var spanIds = spans.stream().map(SpanRecord::spanId).collect(Collectors.toCollection(HashSet::new));
        long traceStart = spans.stream().mapToLong(SpanRecord::startEpochNanos).min().orElseThrow();
        var byStart = Comparator.comparingLong(SpanRecord::startEpochNanos);
        spans.stream()
                .filter(s -> s.parentSpanId() == null || !spanIds.contains(s.parentSpanId()))
                .sorted(byStart)
                .forEach(root -> print(root, spans, traceStart, 0, -1));
        return 0;
    }

    /** @param gapFrom epoch nanos the previous sibling (or the parent start) ended; -1 for roots. */
    private void print(SpanRecord span, List<SpanRecord> all, long traceStart, int depth, long gapFrom) {
        var q = span.cypher() == null ? "" : " [" + span.cypher() + "]";
        var err = span.isError() ? " [ERROR]" : "";
        double gapMs = gapFrom < 0 ? 0 : (span.startEpochNanos() - gapFrom) / 1_000_000.0;
        var gap = gapMs >= 1.0 ? String.format(" gap %.1fms", gapMs) : "";
        parent.out().printf("%s%s%s  %.1fms (+%.1fms)%s%s%n", "  ".repeat(depth), span.name(), q,
                span.durationMs(), (span.startEpochNanos() - traceStart) / 1_000_000.0, gap, err);
        var children = all.stream()
                .filter(s -> span.spanId().equals(s.parentSpanId()))
                .sorted(Comparator.comparingLong(SpanRecord::startEpochNanos))
                .toList();
        long from = span.startEpochNanos();
        for (var c : children) {
            print(c, all, traceStart, depth + 1, from);
            from = Math.max(from, c.endEpochNanos());
        }
    }
}
