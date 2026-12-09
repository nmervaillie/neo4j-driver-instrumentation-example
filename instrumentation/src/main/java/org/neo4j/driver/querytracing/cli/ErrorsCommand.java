package org.neo4j.driver.querytracing.cli;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParentCommand;

@Command(name = "errors", description = "Failed spans grouped by error message.")
final class ErrorsCommand implements Callable<Integer> {

    @ParentCommand
    TraceCli parent;

    @Override
    public Integer call() {
        Map<String, List<SpanRecord>> byMessage = parent.loadStore().spans().stream()
                .filter(SpanRecord::isError)
                .collect(Collectors.groupingBy(s -> s.statusMessage() == null ? "(no message)" : s.statusMessage().replaceAll("\\s+", " ")));
        var out = parent.out();
        out.printf("%6s  %-32s  %s%n", "COUNT", "EXAMPLE_TRACE", "MESSAGE");
        byMessage.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<String, List<SpanRecord>> e) -> e.getValue().size()).reversed())
                .forEach(e -> out.printf("%6d  %-32s  %s%n", e.getValue().size(),
                        e.getValue().get(0).traceId(), e.getKey()));
        return 0;
    }
}
