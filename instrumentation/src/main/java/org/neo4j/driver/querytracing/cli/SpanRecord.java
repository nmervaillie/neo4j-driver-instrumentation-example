package org.neo4j.driver.querytracing.cli;

import java.util.Map;

/** One span as written by JsonlSpanExporter. */
public record SpanRecord(
        String traceId,
        String spanId,
        String parentSpanId,
        String name,
        long startEpochNanos,
        long endEpochNanos,
        long durationNanos,
        String status,
        String statusMessage,
        Map<String, String> attributes) {

    public SpanRecord {
        attributes = attributes == null ? Map.of() : attributes;
    }

    /** True when the fields every command relies on are present. */
    boolean isComplete() {
        return traceId != null && spanId != null && name != null;
    }

    public static final String CYPHER_KEY = "db.query.text";

    public String cypher() {
        return attributes.get(CYPHER_KEY);
    }

    public double durationMs() {
        return durationNanos / 1_000_000.0;
    }

    public boolean isError() {
        return "ERROR".equals(status);
    }
}
