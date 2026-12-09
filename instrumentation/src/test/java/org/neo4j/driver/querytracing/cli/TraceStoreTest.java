package org.neo4j.driver.querytracing.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraceStoreTest {

    @TempDir
    Path dir;

    @Test
    void loadsAllFilesInDirectory() throws Exception {
        var sample = Files.readAllLines(CliTestSupport.SAMPLE);
        Files.write(dir.resolve("one.jsonl"), sample.subList(0, 5));
        Files.write(dir.resolve("two.jsonl"), sample.subList(5, 12));
        var store = TraceStore.load(dir);
        assertEquals(12, store.spans().size());
        assertTrue(store.warnings().isEmpty());
    }

    @Test
    void loadsSingleFile() {
        assertEquals(12, TraceStore.load(CliTestSupport.SAMPLE).spans().size());
    }

    @Test
    void skipsTruncatedLastLineWithWarning() throws Exception {
        var lines = Files.readAllLines(CliTestSupport.SAMPLE);
        var content = String.join("\n", lines) + "\n{\"traceId\":\"abc\",\"spanI";
        Files.writeString(dir.resolve("cut.jsonl"), content);
        var store = TraceStore.load(dir);
        assertEquals(12, store.spans().size());
        assertEquals(1, store.warnings().size());
    }

    @Test
    void missingPathThrowsClearError() {
        var e = assertThrows(CliException.class, () -> TraceStore.load(dir.resolve("nope")));
        assertTrue(e.getMessage().contains("not found"));
    }

    @Test
    void emptyDirectoryThrowsClearError() {
        var e = assertThrows(CliException.class, () -> TraceStore.load(dir));
        assertTrue(e.getMessage().contains("No .jsonl"));
    }

    @Test
    void skipsLineCutInsideMultibyteCharacter() throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        bytes.write(Files.readString(CliTestSupport.SAMPLE).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var partial = "{\"name\":\"caf\u00e9".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        bytes.write(partial, 0, partial.length - 1); // cut the 2-byte 'é' in half
        Files.write(dir.resolve("cut.jsonl"), bytes.toByteArray());
        var store = TraceStore.load(dir);
        assertEquals(12, store.spans().size());
        assertEquals(1, store.warnings().size());
    }

    @Test
    void directoryOfEmptyFilesThrowsClearError() throws Exception {
        Files.writeString(dir.resolve("empty.jsonl"), "");
        var e = assertThrows(CliException.class, () -> TraceStore.load(dir));
        assertTrue(e.getMessage().contains("No spans"));
    }

    @Test
    void skipsRecordsMissingRequiredFieldsAndDefaultsAttributes() throws Exception {
        Files.writeString(dir.resolve("f.jsonl"),
                "{\"name\":\"no ids\"}\n"
                        + "{\"traceId\":\"t\",\"spanId\":\"s\",\"name\":\"n\",\"durationNanos\":1}\n");
        var store = TraceStore.load(dir);
        assertEquals(1, store.spans().size());
        assertEquals(1, store.warnings().size());
        assertTrue(store.spans().get(0).attributes().isEmpty());
        assertEquals(null, store.spans().get(0).cypher());
    }

    private static void zip(Path zipFile, String entryName, String content) throws Exception {
        try (var out = new java.util.zip.ZipOutputStream(Files.newOutputStream(zipFile))) {
            out.putNextEntry(new java.util.zip.ZipEntry(entryName));
            out.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    @Test
    void readsRotatedZipArchivesAlongsidePlainFiles() throws Exception {
        var sample = Files.readAllLines(CliTestSupport.SAMPLE);
        zip(dir.resolve("run.20260101-000000-000.jsonl.zip"), "run.jsonl", String.join("\n", sample.subList(0, 7)) + "\n");
        Files.write(dir.resolve("run.jsonl"), sample.subList(7, 12));
        var store = TraceStore.load(dir);
        assertEquals(12, store.spans().size());
        assertTrue(store.warnings().isEmpty());
    }

    @Test
    void readsASingleZipArchive() throws Exception {
        var zip = dir.resolve("only.jsonl.zip");
        zip(zip, "only.jsonl", Files.readString(CliTestSupport.SAMPLE));
        assertEquals(12, TraceStore.load(zip).spans().size());
    }

    @Test
    void skipsCorruptZipWithWarningAndKeepsOtherFiles() throws Exception {
        Files.writeString(dir.resolve("bad.jsonl.zip"), "this is not a zip");
        Files.write(dir.resolve("good.jsonl"), Files.readAllLines(CliTestSupport.SAMPLE));
        var store = TraceStore.load(dir);
        assertEquals(12, store.spans().size());
        assertEquals(1, store.warnings().size());
        assertTrue(store.warnings().get(0).contains("bad.jsonl.zip"));
    }
}
