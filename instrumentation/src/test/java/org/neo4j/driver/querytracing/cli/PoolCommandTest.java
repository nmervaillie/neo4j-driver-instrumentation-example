package org.neo4j.driver.querytracing.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PoolCommandTest {

    @TempDir
    Path dir;

    @Test
    void poolReportsAcquirePercentiles() {
        var r = CliTestSupport.run("--dir", CliTestSupport.SAMPLE.toString(), "pool");
        assertEquals(0, r.exit(), r.err());
        // connection wait durations 4 and 20 ms
        var cols = r.out().lines().skip(1).findFirst().orElseThrow().trim().split("\\s+");
        assertEquals("2", cols[0]);
        assertEquals("4.0", cols[1]);
        assertEquals("20.0", cols[2]);
        assertEquals("20.0", cols[3]);
    }

    @Test
    void poolWithNoAcquireSpansSaysSo() throws Exception {
        var noPool = Files.readAllLines(CliTestSupport.SAMPLE).stream()
                .filter(l -> !l.contains("connection wait")).toList();
        Files.write(dir.resolve("x.jsonl"), noPool);
        var r = CliTestSupport.run("--dir", dir.toString(), "pool");
        assertEquals(0, r.exit(), r.err());
        assertTrue(r.out().contains("No connection wait spans"));
    }
}
