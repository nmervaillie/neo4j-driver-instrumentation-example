package org.neo4j.driver.querytracing.cli;

import java.io.PrintWriter;
import java.nio.file.Path;
import org.neo4j.driver.querytracing.Tracing;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.ScopeType;
import picocli.CommandLine.Spec;

@Command(
        name = "tracecli",
        description = "Investigate Neo4j driver traces stored as JSON lines.",
        subcommands = {SlowCommand.class, TraceCommand.class, PoolCommand.class, ErrorsCommand.class})
public final class TraceCli {

    @Spec
    CommandSpec spec;

    @Option(
            names = "--dir",
            scope = ScopeType.INHERIT,
            description = "Trace directory or .jsonl file (default: env TRACE_DIR or ./traces).")
    Path dir;

    public static CommandLine commandLine() {
        var cmd = new CommandLine(new TraceCli());
        cmd.setExecutionExceptionHandler((ex, c, parseResult) -> {
            if (ex instanceof CliException) {
                c.getErr().println(ex.getMessage());
                return 1;
            }
            throw ex;
        });
        return cmd;
    }

    public static void main(String[] args) {
        System.exit(commandLine().execute(args));
    }

    TraceStore loadStore() {
        Path path = dir != null ? dir : Path.of(Tracing.env("TRACE_DIR", "traces"));
        var store = TraceStore.load(path);
        store.warnings().forEach(w -> err().println("warning: " + w));
        return store;
    }

    PrintWriter out() {
        return spec.commandLine().getOut();
    }

    PrintWriter err() {
        return spec.commandLine().getErr();
    }
}
