-- =============================================================================
-- ROLLBACK for V2__placement_offer_create.sql
-- (DESTRUCTIVE: deletes recorded offers, document metadata and the audit trail)
--
-- Drops ONLY the objects created by V2. Never touches applications, STUDENT or any
-- other ERP table. Run only with DBA approval. Stored files are not removed.
-- =============================================================================

DROP TABLE PLACEMENT_OFFER_AUDIT;
DROP TABLE PLACEMENT_OFFER_DOCUMENT;
DROP TABLE PLACEMENT_OFFER;
DROP SEQUENCE SEQ_PLACEMENT_OFFER_AUDIT;
DROP SEQUENCE SEQ_PLACEMENT_OFFER_DOC;
DROP SEQUENCE SEQ_PLACEMENT_OFFER;
