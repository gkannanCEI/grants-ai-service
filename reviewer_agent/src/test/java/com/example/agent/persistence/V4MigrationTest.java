package com.example.agent.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Applies V1..V3, inserts "pre-existing" rows, then applies V4 on top, exactly as
 * happens when the service is upgraded against a database that already has documents.
 */
@Testcontainers
class V4MigrationTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16");

    private Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    @Test
    void appliesCleanlyOverExistingRows_andBackfillsThem() throws Exception {
        flyway("3").migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, file_name, status, created_at) "
                    + "VALUES ('old-1', 'APP-1', 'plan.pdf', 'INDEXED', now())");
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, file_name, status, created_at) "
                    + "VALUES ('old-null-name', 'APP-1', NULL, 'FAILED', now())");
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, file_name, status, created_at) "
                    + "VALUES ('old-long', 'APP-1', '" + "n".repeat(400) + "', 'INDEXED', now())");
        }

        flyway("latest").migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            // normal row: title = file name, defaults for the rest
            try (ResultSet rs = s.executeQuery("SELECT * FROM indexed_document WHERE document_id = 'old-1'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("title")).isEqualTo("plan.pdf");
                assertThat(rs.getString("document_type")).isEqualTo("OTHER");
                assertThat(rs.getString("description")).isNull();
                assertThat(rs.getBoolean("opt_extract_knowledge_objects")).isTrue();
                assertThat(rs.getBoolean("opt_build_ontology")).isTrue();
                assertThat(rs.getBoolean("opt_generate_policy_objects")).isTrue();
            }
            // file_name NULL: title is still never null
            try (ResultSet rs = s.executeQuery("SELECT title FROM indexed_document WHERE document_id = 'old-null-name'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("title")).isEqualTo("unknown");
            }
            // file_name longer than the 255-char title column: migration must not fail
            try (ResultSet rs = s.executeQuery("SELECT title FROM indexed_document WHERE document_id = 'old-long'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("title")).hasSize(255);
            }
            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM indexed_document WHERE title IS NULL")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    void newRowsInsertedWithoutTheNewColumnsGetDefaults_andTypeIsConstrained() throws Exception {
        flyway("latest").migrate();   // already at latest if the other test ran first: a no-op

        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, file_name, status, created_at) "
                    + "VALUES ('new-1', 'APP-2', 'x.txt', 'INDEXED', now())");
            try (ResultSet rs = s.executeQuery(
                    "SELECT document_type, opt_extract_knowledge_objects, opt_build_ontology, "
                            + "opt_generate_policy_objects FROM indexed_document WHERE document_id = 'new-1'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("OTHER");
                assertThat(rs.getBoolean(2)).isTrue();
                assertThat(rs.getBoolean(3)).isTrue();
                assertThat(rs.getBoolean(4)).isTrue();
            }

            assertThatThrownBy(() -> s.executeUpdate(
                    "INSERT INTO indexed_document (document_id, application_id, status, created_at, document_type) "
                            + "VALUES ('bad-1', 'APP-2', 'INDEXED', now(), 'CONTRACT')"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("chk_indexed_document_document_type");

            for (String type : new String[] {"BRD", "IMPLEMENTATION_PLAN", "POLICY_MANUAL", "REGULATION", "OTHER"}) {
                s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, status, created_at, document_type) "
                        + "VALUES ('ok-" + type + "', 'APP-2', 'INDEXED', now(), '" + type + "')");
            }
        }
    }
}
