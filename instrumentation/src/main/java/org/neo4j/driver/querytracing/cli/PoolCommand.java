package org.neo4j.driver.querytracing.cli;

import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParentCommand;

@Command(name = "pool", description = "Connection pool acquire wait statistics.")
final class PoolCommand implements Callable<Integer> {

    /** Span name the driver uses for pool acquisition. */
    static final String ACQUIRE_SPAN = "connection wait";

    @ParentCommand
    TraceCli parent;

    @Override
    public Integer call() {
        var waits = parent.loadStore().spans().stream()
                .filter(s -> ACQUIRE_SPAN.equals(s.name()))
                .map(SpanRecord::durationMs)
                .toList();
        var out = parent.out();
        if (waits.isEmpty()) {
            out.println("No " + ACQUIRE_SPAN + " spans found.");
            return 0;
        }
        out.printf("%6s %10s %10s %10s%n", "COUNT", "P50(ms)", "P95(ms)", "MAX(ms)");
        out.printf("%6d %10.1f %10.1f %10.1f%n", waits.size(), Stats.percentile(waits, 50),
                Stats.percentile(waits, 95), Stats.percentile(waits, 100));
        return 0;
    }
}
