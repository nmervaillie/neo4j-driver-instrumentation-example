package org.neo4j.driver.querytracing.cli;

/** User-facing error: message printed to stderr, exit code 1, no stack trace. */
public final class CliException extends RuntimeException {
    public CliException(String message) {
        super(message);
    }
}
