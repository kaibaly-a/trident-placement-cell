-- Rollback of V3__drive_institution_create.sql. Stop the new backend first.
-- WARNING: drives created after V3 lose their institution, so an MBA or MCA drive for one
-- institution would then match both. Export this list and decide what to do with it first:
--   SELECT DRIVE_ID, INSTITUTION, COURSE, BRANCH_CODE FROM DRIVE_ELIGIBILITY WHERE INSTITUTION IS NOT NULL;

ALTER TABLE DRIVE_ELIGIBILITY DROP CONSTRAINT CK_DE_INSTITUTION;
ALTER TABLE DRIVE_ELIGIBILITY DROP COLUMN INSTITUTION;

ALTER TABLE ADMINS DROP CONSTRAINT CK_ADMINS_INSTITUTION;
ALTER TABLE ADMINS DROP COLUMN INSTITUTION;
