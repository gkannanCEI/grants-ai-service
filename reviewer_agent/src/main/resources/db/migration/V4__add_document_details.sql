-- =============================================================
-- V4 - document details captured at upload time
--
-- Adds the optional details a consuming UI collects per upload
-- (type, title, description) and three processing-option flags.
-- The flags are STORED ONLY for now; they do not change ingestion.
--
-- Column names/types mirror com.example.agent.persistence.IndexedDocument
-- so Hibernate (ddl-auto=validate) validates cleanly.
-- Existing rows get document_type = 'OTHER' and all flags TRUE via the defaults.
-- =============================================================
ALTER TABLE indexed_document
    ADD COLUMN document_type  VARCHAR(40)  NOT NULL DEFAULT 'OTHER',
    ADD COLUMN title          VARCHAR(255),
    ADD COLUMN description    VARCHAR(2000),
    ADD COLUMN opt_extract_knowledge_objects BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN opt_build_ontology            BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN opt_generate_policy_objects   BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE indexed_document
    ADD CONSTRAINT chk_indexed_document_document_type
    CHECK (document_type IN ('BRD','IMPLEMENTATION_PLAN','POLICY_MANUAL','REGULATION','OTHER'));

-- Backfill existing rows so title is never null in responses.
-- file_name is VARCHAR(1024) but title is VARCHAR(255), so cut to 255 to keep the
-- migration from failing on a long file name; file_name may also be NULL (ingest
-- falls back to 'unknown' for a missing name).
UPDATE indexed_document
   SET title = COALESCE(LEFT(file_name, 255), 'unknown')
 WHERE title IS NULL;
