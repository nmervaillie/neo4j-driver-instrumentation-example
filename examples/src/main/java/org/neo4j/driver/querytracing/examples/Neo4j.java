package org.neo4j.driver.querytracing.examples;

import org.neo4j.driver.querytracing.Tracing;

/** Connection settings shared by the examples (match docker-compose.yml). */
final class Neo4j {

    static final String URI = Tracing.env("NEO4J_URI", "bolt://localhost:17687");
    static final String USER = "neo4j";
    static final String PASSWORD = "password";

    private Neo4j() {}
}
