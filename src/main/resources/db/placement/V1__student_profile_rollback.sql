-- =============================================================================
-- ROLLBACK for V1__student_profile_create.sql  (DESTRUCTIVE: deletes profile data)
--
-- Drops ONLY the objects created by V1. Never touches ERP tables.
-- Run only with DBA approval, typically on a development schema. Uploaded files in
-- the storage directory are not removed by this script.
-- =============================================================================

DROP TABLE PLACEMENT_STUDENT_DOCUMENT;
DROP TABLE PLACEMENT_STUDENT_SKILL;
DROP TABLE PLACEMENT_STUDENT_PROFILE;
DROP SEQUENCE SEQ_PLACEMENT_DOCUMENT;
DROP SEQUENCE SEQ_PLACEMENT_SKILL;
