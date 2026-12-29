-- =============================================================================
-- Institution-aware drive eligibility.
--
-- * Additive only: two nullable columns and their check constraints. No row is updated.
--   DRIVE_ELIGIBILITY.INSTITUTION  institution of an eligible program (TAT / TACT). NULL = the
--                                  drive was created before this change; it keeps matching
--                                  students exactly as before (branch, course and year, at any
--                                  institution).
--   ADMINS.INSTITUTION             default institution of a TPO on the drive form. NULL = no default.
--                                  It is a convenience, not an access restriction. It can be set
--                                  on the admin "TPO Users" page.
-- * Must be reviewed and run by the DBA / IT team BEFORE the new backend is started
--   (spring.jpa.hibernate.ddl-auto=validate checks that these columns exist).
-- * Works on Oracle 11g.
-- * Rollback: V3__drive_institution_rollback.sql
-- =============================================================================

ALTER TABLE DRIVE_ELIGIBILITY ADD (INSTITUTION VARCHAR2(10));
ALTER TABLE DRIVE_ELIGIBILITY ADD CONSTRAINT CK_DE_INSTITUTION CHECK (INSTITUTION IN ('TAT', 'TACT'));

ALTER TABLE ADMINS ADD (INSTITUTION VARCHAR2(10));
ALTER TABLE ADMINS ADD CONSTRAINT CK_ADMINS_INSTITUTION CHECK (INSTITUTION IN ('TAT', 'TACT'));
