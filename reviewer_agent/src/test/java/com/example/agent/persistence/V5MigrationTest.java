package com.example.agent.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Applies V1..V4, inserts "pre-existing" documents (including several uploads of the same
 * document, and failed startup attempts), then applies V5 on top, exactly as happens when the
 * service is upgraded against a database that already holds documents.
 */
@Testcontainers
class V5MigrationTest {

    // Instance field on purpose: JUnit starts a fresh container for every test method, so each
    // test begins on an empty database and can control exactly which migrations have run.
    @Container
    final PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16");

    private Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
    }

    private static void insert(Statement s, String id, String app, String type, String title,
                               String status, String createdAt) throws SQLException {
        s.executeUpdate("INSERT INTO indexed_document "
                + "(document_id, application_id, document_type, title, file_name, status, created_at) VALUES ('"
                + id + "','" + app + "','" + type + "'," + (title == null ? "NULL" : "'" + title + "'")
                + ",'f.pdf','" + status + "','" + createdAt + "')");
    }

    private static Map<String, Integer> versions(Statement s) throws SQLException {
        Map<String, Integer> out = new HashMap<>();
        try (ResultSet rs = s.executeQuery("SELECT document_id, version FROM indexed_document")) {
            while (rs.next()) {
                String id = rs.getString(1);
                int v = rs.getInt(2);
                boolean isNull = rs.wasNull();      // must be read right after getInt, before any other getter
                out.put(id, isNull ? null : v);
            }
        }
        return out;
    }

    @Test
    void numbersExistingDocumentsPerKey_oldestFirst_andLeavesNonIndexedRowsUnversioned() throws Exception {
        flyway("4").migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            // the same document uploaded three times (title differs only by case in the middle one)
            insert(s, "brd-march",  "APP-1", "BRD", "Funding BRD", "INDEXED", "2026-03-01T00:00:00Z");
            insert(s, "brd-jan",    "APP-1", "BRD", "Funding BRD", "INDEXED", "2026-01-01T00:00:00Z");
            insert(s, "brd-feb",    "APP-1", "BRD", "funding brd", "INDEXED", "2026-02-01T00:00:00Z");
            // different key: different title, different type, different application
            insert(s, "other-title", "APP-1", "BRD",                 "Budget BRD",  "INDEXED", "2026-01-05T00:00:00Z");
            insert(s, "other-type",  "APP-1", "IMPLEMENTATION_PLAN", "Funding BRD", "INDEXED", "2026-01-06T00:00:00Z");
            insert(s, "other-app",   "APP-2", "BRD",                 "Funding BRD", "INDEXED", "2026-01-07T00:00:00Z");
            // failed startup attempts of one file: same key, many rows, must not block the migration
            insert(s, "fail-1", "APP-1", "OTHER", "scan", "FAILED", "2026-01-08T00:00:00Z");
            insert(s, "fail-2", "APP-1", "OTHER", "scan", "FAILED", "2026-01-09T00:00:00Z");
            insert(s, "fail-3", "APP-1", "OTHER", "scan", "FAILED", "2026-01-10T00:00:00Z");
        }

        flyway("5").migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            Map<String, Integer> v = versions(s);
            // oldest upload is version 1, regardless of title capitalisation
            assertThat(v.get("brd-jan")).isEqualTo(1);
            assertThat(v.get("brd-feb")).isEqualTo(2);
            assertThat(v.get("brd-march")).isEqualTo(3);
            // other keys each start at 1
            assertThat(v.get("other-title")).isEqualTo(1);
            assertThat(v.get("other-type")).isEqualTo(1);
            assertThat(v.get("other-app")).isEqualTo(1);
            // failed rows carry no version
            assertThat(v.get("fail-1")).isNull();
            assertThat(v.get("fail-2")).isNull();
            assertThat(v.get("fail-3")).isNull();

            // new column is empty for everything that existed before
            try (ResultSet rs = s.executeQuery(
                    "SELECT count(*) FROM indexed_document WHERE generation_request_id IS NOT NULL")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    /** The first, non-repeatable version of V5, as it was run outside Flyway on the dev database. */
    private static final String ORIGINAL_V5_SQL = """
            ALTER TABLE indexed_document
                ADD COLUMN generation_request_id VARCHAR(128),
                ADD COLUMN version               INTEGER;
            UPDATE indexed_document d
               SET version = r.rn
              FROM (SELECT document_id,
                           row_number() OVER (PARTITION BY application_id, document_type, lower(title)
                                              ORDER BY created_at, document_id) AS rn
                      FROM indexed_document WHERE status = 'INDEXED') r
             WHERE d.document_id = r.document_id;
            ALTER TABLE indexed_document
                ADD CONSTRAINT chk_indexed_document_version CHECK (version IS NULL OR version >= 1);
            CREATE UNIQUE INDEX ux_indexed_document_version
                ON indexed_document (application_id, document_type, lower(title), version)
             WHERE status = 'INDEXED';
            CREATE INDEX idx_doc_generation_request_id ON indexed_document (generation_request_id);
            """;

    private static int count(Statement s, String sql) throws SQLException {
        try (ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    void succeedsWhenItsObjectsAlreadyExistOutsideFlyway_andChangesNothing() throws Exception {
        flyway("4").migrate();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            insert(s, "brd-1", "APP-1", "BRD", "Funding BRD", "INDEXED", "2026-01-01T00:00:00Z");
            insert(s, "brd-2", "APP-1", "BRD", "Funding BRD", "INDEXED", "2026-02-01T00:00:00Z");
            insert(s, "fail",  "APP-1", "BRD", "Funding BRD", "FAILED",  "2026-03-01T00:00:00Z");
            s.execute(ORIGINAL_V5_SQL);                                   // applied by hand, no history row
            // after that, an explicit version 7 was stored for the same document
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, document_type, title, "
                    + "status, created_at, version, generation_request_id) "
                    + "VALUES ('brd-7','APP-1','BRD','Funding BRD','INDEXED','2026-04-01T00:00:00Z',7,'GEN-1')");
        }
        Map<String, Integer> before;
        try (Connection c = connect(); Statement s = c.createStatement()) {
            before = versions(s);
        }

        flyway("latest").migrate();                                       // used to fail: column already exists

        try (Connection c = connect(); Statement s = c.createStatement()) {
            assertThat(versions(s)).isEqualTo(before);                    // no version renumbered
            assertThat(count(s, "SELECT count(*) FROM flyway_schema_history WHERE version = '5' AND success"))
                    .isEqualTo(1);
            // nothing was created twice
            assertThat(count(s, "SELECT count(*) FROM pg_constraint WHERE conname = 'chk_indexed_document_version'"))
                    .isEqualTo(1);
            assertThat(count(s, "SELECT count(*) FROM pg_indexes WHERE indexname IN "
                    + "('ux_indexed_document_version','idx_doc_generation_request_id')")).isEqualTo(2);
            assertThat(count(s, "SELECT count(*) FROM indexed_document WHERE generation_request_id = 'GEN-1'"))
                    .isEqualTo(1);
        }
    }

    @Test
    void rowsLeftWithoutAVersion_areNumberedAfterTheHighestExistingVersionOfTheirDocument() throws Exception {
        flyway("4").migrate();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute(ORIGINAL_V5_SQL);
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, document_type, title, "
                    + "status, created_at, version) VALUES ('v2','APP-1','BRD','Funding BRD','INDEXED',now(),2)");
            insert(s, "late-a", "APP-1", "BRD", "FUNDING BRD", "INDEXED", "2026-05-01T00:00:00Z");
            insert(s, "late-b", "APP-1", "BRD", "Funding BRD", "INDEXED", "2026-06-01T00:00:00Z");
            insert(s, "new-doc", "APP-1", "BRD", "Budget BRD", "INDEXED", "2026-05-01T00:00:00Z");
        }

        flyway("latest").migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            Map<String, Integer> v = versions(s);
            assertThat(v.get("v2")).isEqualTo(2);
            assertThat(v.get("late-a")).isEqualTo(3);      // continues after the existing 2, oldest first
            assertThat(v.get("late-b")).isEqualTo(4);
            assertThat(v.get("new-doc")).isEqualTo(1);     // a document with no versions starts at 1
        }
    }

    @Test
    void uniqueIndexRejectsTwoIndexedRowsWithTheSameKeyAndVersion_butNotFailedOnes() throws Exception {
        flyway("5").migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, document_type, title, "
                    + "status, created_at, version) VALUES ('u1','APP-U','BRD','Same Doc','INDEXED',now(),1)");

            // same key + version, title in a different case: rejected
            assertThatThrownBy(() -> s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, "
                    + "document_type, title, status, created_at, version) "
                    + "VALUES ('u2','APP-U','BRD','SAME DOC','INDEXED',now(),1)"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("ux_indexed_document_version");

            // next version is fine
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, document_type, title, "
                    + "status, created_at, version) VALUES ('u3','APP-U','BRD','Same Doc','INDEXED',now(),2)");

            // FAILED rows are outside the unique index, even with the same key and a version value
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, document_type, title, "
                    + "status, created_at, version) VALUES ('f1','APP-U','BRD','Same Doc','FAILED',now(),1)");
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, document_type, title, "
                    + "status, created_at, version) VALUES ('f2','APP-U','BRD','Same Doc','FAILED',now(),1)");
        }
    }

    @Test
    void versionMustBeAtLeastOne() throws Exception {
        flyway("5").migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            assertThatThrownBy(() -> s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, "
                    + "document_type, title, status, created_at, version) "
                    + "VALUES ('z0','APP-Z','BRD','T','INDEXED',now(),0)"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("chk_indexed_document_version");
        }
    }

    @Test
    void generationRequestIdColumnHoldsAtMost128Characters() throws Exception {
        flyway("5").migrate();

        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, status, created_at, "
                    + "generation_request_id) VALUES ('g128','APP-G','INDEXED',now(),'" + "g".repeat(128) + "')");
            assertThatThrownBy(() -> s.executeUpdate("INSERT INTO indexed_document (document_id, application_id, "
                    + "status, created_at, generation_request_id) "
                    + "VALUES ('g129','APP-G','INDEXED',now(),'" + "g".repeat(129) + "')"))
                    .isInstanceOf(SQLException.class);
        }
    }
}
