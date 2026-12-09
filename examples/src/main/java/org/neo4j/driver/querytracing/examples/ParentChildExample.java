package org.neo4j.driver.querytracing.examples;

import io.opentelemetry.api.trace.StatusCode;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Config;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.querytracing.Tracing;

/**
 * An application span ("checkout") wraps a session with an explicit transaction and a failing query.
 * Driver spans nest under it because the app span is the current OTel context.
 */
public final class ParentChildExample {

    private static Tracing tracing;

    public static void main(String[] args) {
        tracing = Tracing.start("parentchild-" + System.currentTimeMillis());
        try {
            run();
        } finally {
            tracing.close();
        }
    }

    private static void run() {
        var config = Config.builder().withObservationProvider(tracing.observationProvider()).build();
        try (var driver = GraphDatabase.driver(Neo4j.URI, AuthTokens.basic(Neo4j.USER, Neo4j.PASSWORD), config)) {
            var span = tracing.tracer().spanBuilder("checkout").startSpan();
            try (var ignored = span.makeCurrent();
                    var session = driver.session()) {
                try (var tx = session.beginTransaction()) {
                    tx.run("CREATE (:Order {id: $id})", java.util.Map.of("id", 1)).consume();
                    tx.run("MATCH (o:Order) RETURN count(o) AS c").single();
                    tx.commit();
                }
                try {
                    session.run("THIS IS NOT CYPHER").consume();
                } catch (Exception e) {
                    span.recordException(e);
                    span.setStatus(StatusCode.ERROR, "checkout query failed");
                    System.out.println("expected failure: " + e.getMessage());
                }
            } finally {
                span.end();
            }
            System.out.println("trace id: " + span.getSpanContext().getTraceId());
            tracing.traceFile().ifPresent(file -> System.out.println("trace file: " + file));
        }
    }
}
