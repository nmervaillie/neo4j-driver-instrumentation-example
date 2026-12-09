package org.neo4j.driver.querytracing.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SlowCommandTest {

    private static String[] rows(String out) {
        return Arrays.stream(out.split("\n")).skip(1).filter(l -> !l.isBlank()).toArray(String[]::new);
    }

    @Test
    void ranksGroupsByMaxDuration() {
        var r = CliTestSupport.run("--dir", CliTestSupport.SAMPLE.toString(), "slow");
        assertEquals(0, r.exit(), r.err());
        var rows = rows(r.out());
        assertEquals(3, rows.length);
        assertTrue(rows[0].endsWith("MATCH (n) RETURN n"));
        assertTrue(rows[1].endsWith("RETURN 1"));
        assertTrue(rows[2].endsWith("BAD CYPHER"));
    }

    @Test
    void computesCountAndPercentiles() {
        var r = CliTestSupport.run("--dir", CliTestSupport.SAMPLE.toString(), "slow");
        // durations 10,20,30,100 ms -> count 4, p50 20.0, p95 100.0, max 100.0
        var cols = rows(r.out())[0].trim().split("\\s+");
        assertEquals("4", cols[0]);
        assertEquals("20.0", cols[1]);
        assertEquals("100.0", cols[2]);
        assertEquals("100.0", cols[3]);
    }

    @Test
    void ignoresSpansWithoutCypher() {
        var r = CliTestSupport.run("--dir", CliTestSupport.SAMPLE.toString(), "slow");
        assertFalse(r.out().contains("null"));
        assertFalse(r.out().contains("checkout"));
    }

    @Test
    void topLimitsRows() {
        var r = CliTestSupport.run("--dir", CliTestSupport.SAMPLE.toString(), "slow", "--top", "1");
        assertEquals(1, rows(r.out()).length);
    }

    @Test
    void missingDirectoryExitsNonZeroWithoutStackTrace() {
        var r = CliTestSupport.run("--dir", "does/not/exist", "slow");
        assertEquals(1, r.exit());
        assertTrue(r.err().contains("not found"));
        assertFalse(r.err().contains("\tat "));
    }

    @Test
    void nonPositiveTopFailsWithMessage() {
        var r = CliTestSupport.run("--dir", CliTestSupport.SAMPLE.toString(), "slow", "--top", "-1");
        assertEquals(1, r.exit());
        assertTrue(r.err().contains("--top"));
        assertFalse(r.err().contains("\tat "));
    }
}
