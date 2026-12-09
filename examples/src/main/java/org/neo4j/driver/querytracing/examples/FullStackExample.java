package org.neo4j.driver.querytracing.examples;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Config;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.querytracing.Tracing;

/**
 * Realistic workload: mixed fast/slow/failing queries from 8 threads over a pool of 2 connections,
 * so pool waits show up. Set OTLP_ENDPOINT=http://localhost:4317 to also see traces in Jaeger.
 */
public final class FullStackExample {

    private static Tracing tracing;

    public static void main(String[] args) throws Exception {
        tracing = Tracing.start("fullstack-" + System.currentTimeMillis());
        try {
            run();
        } finally {
            tracing.close();
        }
    }

    private static void run() throws Exception {
        var config = Config.builder()
                .withObservationProvider(tracing.observationProvider())
                .withMaxConnectionPoolSize(2)
                .build();
        try (var driver = GraphDatabase.driver(Neo4j.URI, AuthTokens.basic(Neo4j.USER, Neo4j.PASSWORD), config)) {
            ExecutorService executor = Executors.newFixedThreadPool(8);
            IntStream.range(0, 200).forEach(i -> executor.submit(() -> work(driver, i)));
            executor.shutdown();
            if (!executor.awaitTermination(2, TimeUnit.MINUTES)) {
                System.err.println("warning: workload did not finish within 2 minutes, stopping it");
                executor.shutdownNow();
            }
            tracing.traceFile().ifPresent(file -> System.out.println("trace file: " + file));
        }
    }

    private static void work(org.neo4j.driver.Driver driver, int i) {
        try {
            switch (i % 10) {
                case 0 -> driver.executableQuery("UNWIND range(1, 2000000) AS x RETURN sum(x) AS s").execute();
                case 1 -> driver.executableQuery("THIS IS NOT CYPHER").execute();
                case 2, 3, 4 -> driver.executableQuery("CREATE (:Item {n: $n})")
                        .withParameters(java.util.Map.of("n", i)).execute();
                default -> driver.executableQuery("MATCH (i:Item) RETURN count(i) AS c").execute();
            }
        } catch (Exception expected) {
            // failures are part of the workload
        }
    }
}
