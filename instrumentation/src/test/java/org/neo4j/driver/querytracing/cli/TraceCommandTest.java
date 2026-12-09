package org.neo4j.driver.querytracing.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TraceCommandTest {

    private static final String SAMPLE = CliTestSupport.SAMPLE.toString();

    @Test
    void traceRendersNestedTree() {
        var r = CliTestSupport.run("--dir", SAMPLE, "trace", "a".repeat(32));
        assertEquals(0, r.exit(), r.err());
        var lines = r.out().split("\n");
        assertEquals(5, lines.length);
        assertTrue(lines[0].startsWith("checkout") && lines[0].contains("200.0ms") && lines[0].contains("+0.0ms"));
        assertTrue(lines[1].startsWith("  session execute") && lines[1].contains("+5.0ms"));
        assertTrue(lines[2].startsWith("    connection wait"));
        assertTrue(lines[3].startsWith("    transaction run") && lines[3].contains("MATCH (n) RETURN n"));
        assertTrue(lines[4].startsWith("    transaction run") && lines[4].contains("RETURN 1"));
    }

    @Test
    void traceMarksErrors() {
        var r = CliTestSupport.run("--dir", SAMPLE, "trace", "b".repeat(32));
        assertTrue(r.out().lines().anyMatch(l -> l.contains("BAD CYPHER") && l.contains("[ERROR]")));
    }

    @Test
    void traceUnknownIdFailsWithMessage() {
        var r = CliTestSupport.run("--dir", SAMPLE, "trace", "deadbeef");
        assertEquals(1, r.exit());
        assertTrue(r.err().contains("not found"));
    }

    @Test
    void orphanSpanRendersAsRoot() {
        var r = CliTestSupport.run("--dir", SAMPLE, "trace", "c".repeat(32));
        assertEquals(0, r.exit(), r.err());
        var lines = r.out().split("\n");
        assertEquals(3, lines.length);
        assertTrue(java.util.Arrays.stream(lines).noneMatch(l -> l.startsWith(" ")));
    }

    @Test
    void traceAcceptsIdPrefix() {
        var r = CliTestSupport.run("--dir", SAMPLE, "trace", "aaaa");
        assertEquals(0, r.exit(), r.err());
        assertFalse(r.out().isBlank());
    }

    @Test
    void traceShowsGapsBetweenSiblings() {
        var lines = CliTestSupport.run("--dir", SAMPLE, "trace", "a".repeat(32)).out().split("\n");
        assertTrue(lines[2].contains("gap 1.0ms"), lines[2]); // first child starts 1ms after parent
        assertFalse(lines[3].contains("gap"), lines[3]); // starts exactly when previous sibling ended
        assertTrue(lines[4].contains("gap 5.0ms"), lines[4]); // 5ms after previous sibling ended
    }
}
