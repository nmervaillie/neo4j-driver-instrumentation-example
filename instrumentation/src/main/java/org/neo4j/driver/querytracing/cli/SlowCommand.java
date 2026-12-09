package org.neo4j.driver.querytracing.cli;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

@Command(name = "slow", description = "Slowest Cypher queries, grouped by query text.")
final class SlowCommand implements Callable<Integer> {

    @ParentCommand
    TraceCli parent;

    @Option(names = "--top", description = "Rows to show (default: ${DEFAULT-VALUE}).")
    int top = 10;

    @Override
    public Integer call() {
        if (top < 1) {
            throw new CliException("--top must be at least 1");
        }
        var store = parent.loadStore();
        Map<String, List<Double>> byQuery = store.spans().stream()
                .filter(s -> s.cypher() != null)
                .collect(Collectors.groupingBy(SpanRecord::cypher, Collectors.mapping(SpanRecord::durationMs, Collectors.toList())));
        var out = parent.out();
        out.printf("%6s %10s %10s %10s  %s%n", "COUNT", "P50(ms)", "P95(ms)", "MAX(ms)", "QUERY");
        byQuery.entrySet().stream()
                .sorted(Comparator.comparingDouble((Map.Entry<String, List<Double>> e) ->
                        e.getValue().stream().mapToDouble(Double::doubleValue).max().orElse(0)).reversed())
                .limit(top)
                .forEach(e -> {
                    var v = e.getValue();
                    out.printf("%6d %10.1f %10.1f %10.1f  %s%n", v.size(), Stats.percentile(v, 50),
                            Stats.percentile(v, 95), Stats.percentile(v, 100), e.getKey());
                });
        return 0;
    }
}
