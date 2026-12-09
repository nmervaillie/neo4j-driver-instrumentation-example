package org.neo4j.driver.querytracing.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ErrorsCommandTest {

    @Test
    void errorsGroupsByMessage() {
        var r = CliTestSupport.run("--dir", CliTestSupport.SAMPLE.toString(), "errors");
        assertEquals(0, r.exit(), r.err());
        var rows = r.out().lines().skip(1).toList();
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).contains("Syntax error"));
        assertTrue(rows.get(0).contains("b".repeat(32)));
        assertTrue(rows.get(0).trim().startsWith("1"));
    }

    @Test
    void errorWithoutMessageIsLabelled() throws Exception {
        var dir = java.nio.file.Files.createTempDirectory("errs");
        var line = java.nio.file.Files.readAllLines(CliTestSupport.SAMPLE).stream()
                .filter(l -> l.contains("Syntax error")).findFirst().orElseThrow()
                .replace("\"statusMessage\": \"Syntax error\"", "\"statusMessage\": null");
        java.nio.file.Files.writeString(dir.resolve("e.jsonl"), line + "\n");
        var r = CliTestSupport.run("--dir", dir.toString(), "errors");
        assertTrue(r.out().contains("(no message)"), r.out());
    }
}
