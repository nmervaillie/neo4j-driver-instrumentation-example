package org.neo4j.driver.querytracing.examples;

import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Config;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.querytracing.Tracing;

/** Minimal run: two queries, spans written to the trace file. */
public final class BasicExample {

    private static Tracing tracing;

    public static void main(String[] args) {
        // Observability: start tracing and hand its observation provider to the driver config.
        tracing = Tracing.start("basic-" + System.currentTimeMillis());
        try {
            var config = Config.builder().withObservationProvider(tracing.observationProvider()).build();
            run(config);
            tracing.traceFile().ifPresent(file -> System.out.println("trace file: " + file));
        } finally {
            tracing.close();
        }
    }

    /** Neo4j only: nothing here knows about tracing. */
    private static void run(Config config) {
        try (var driver = GraphDatabase.driver(Neo4j.URI, AuthTokens.basic(Neo4j.USER, Neo4j.PASSWORD), config)) {
            var one = driver.executableQuery("RETURN 1 AS n").execute();
            System.out.println("RETURN 1 -> " + one.records().get(0).get("n"));
            var count = driver.executableQuery("MATCH (n) RETURN count(n) AS c").execute();
            System.out.println("node count -> " + count.records().get(0).get("c"));
        }
    }
}
