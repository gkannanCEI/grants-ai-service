-- =============================================================
-- V5 - generation request grouping + document versioning
--
-- generation_request_id : optional caller-supplied id that groups the documents
--                         belonging to one AI generation request.
-- version               : version of a document. Two uploads are versions of the
--                         SAME document when application_id, document_type and
--                         lower(title) are equal. Only INDEXED rows carry a
--                         version; FAILED / PENDING rows keep it NULL.
--
-- Column names/types mirror com.example.agent.persistence.IndexedDocument
-- so Hibernate (ddl-auto=validate) validates cleanly.
--
-- Re-runnable on purpose: every statement is a no-op when its object already
-- exists, and the backfill only numbers rows that have no version yet. This lets
-- V5 succeed on a database where these objects were created outside Flyway
-- (Flyway then simply records V5 as applied).
-- =============================================================
ALTER TABLE indexed_document
    ADD COLUMN IF NOT EXISTS generation_request_id VARCHAR(128),
    ADD COLUMN IF NOT EXISTS version               INTEGER;

-- Number INDEXED rows that have no version yet, inside each document key, oldest
-- upload first, continuing after any version the key already has. On a fresh
-- database no row has a version, so this numbers every key 1, 2, 3, ...
UPDATE indexed_document d
   SET version = COALESCE(m.max_version, 0) + r.rn
  FROM (
        SELECT document_id, application_id, document_type, lower(title) AS title_key,
               row_number() OVER (
                   PARTITION BY application_id, document_type, lower(title)
                   ORDER BY created_at, document_id
               ) AS rn
          FROM indexed_document
         WHERE status = 'INDEXED'
           AND version IS NULL
       ) r
  LEFT JOIN (
        SELECT application_id, document_type, lower(title) AS title_key, max(version) AS max_version
          FROM indexed_document
         WHERE status = 'INDEXED'
           AND version IS NOT NULL
         GROUP BY application_id, document_type, lower(title)
       ) m
    ON  m.application_id = r.application_id
   AND m.document_type  = r.document_type
   AND m.title_key IS NOT DISTINCT FROM r.title_key
 WHERE d.document_id = r.document_id;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conname  = 'chk_indexed_document_version'
           AND conrelid = 'indexed_document'::regclass
    ) THEN
        ALTER TABLE indexed_document
            ADD CONSTRAINT chk_indexed_document_version CHECK (version IS NULL OR version >= 1);
    END IF;
END
$$;

-- One INDEXED row per (document key, version). Limited to INDEXED rows on purpose:
-- failed startup attempts create several FAILED rows for the same file and must
-- not collide with each other or with a real version.
CREATE UNIQUE INDEX IF NOT EXISTS ux_indexed_document_version
    ON indexed_document (application_id, document_type, lower(title), version)
 WHERE status = 'INDEXED';

CREATE INDEX IF NOT EXISTS idx_doc_generation_request_id ON indexed_document (generation_request_id);
