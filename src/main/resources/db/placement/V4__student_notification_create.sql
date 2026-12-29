-- =============================================================================
-- Student notifications for new drives, offers and offer letters.
--
-- * Additive only: one new table, one sequence and two indexes. No existing table is
--   altered and no rows are inserted, so students are not notified about past events.
-- * Must be reviewed and run by the DBA / IT team BEFORE the new backend is started
--   (spring.jpa.hibernate.ddl-auto=validate checks that this table exists).
-- * Works on Oracle 11g. Needs only DRIVES(ID).
-- * Rollback: V4__student_notification_rollback.sql
--
-- Round and final results stay in SHORTLIST_NOTIFICATIONS. That table needs an application,
-- which does not exist yet when a drive is published.
-- REGDNO has no foreign key to STUDENT (same as ELIGIBLE_DRIVES), so the ERP can manage its
-- student records without being blocked by portal messages.
-- =============================================================================

CREATE SEQUENCE SEQ_STUDENT_NOTIFICATION START WITH 1 INCREMENT BY 1 CACHE 100;

CREATE TABLE STUDENT_NOTIFICATION (
    NOTIFICATION_ID  NUMBER(19)      NOT NULL,
    REGDNO           VARCHAR2(255)   NOT NULL,
    TYPE             VARCHAR2(30)    NOT NULL,
    DRIVE_ID         NUMBER(19)      NOT NULL,
    CREATED_AT       TIMESTAMP(6)    NOT NULL,
    READ_AT          TIMESTAMP(6),
    CONSTRAINT PK_STUDENT_NOTIFICATION PRIMARY KEY (NOTIFICATION_ID),
    -- Deleting a drive (allowed only without applications) also removes its notifications.
    CONSTRAINT FK_SNO_DRIVE FOREIGN KEY (DRIVE_ID) REFERENCES DRIVES (ID) ON DELETE CASCADE,
    CONSTRAINT CK_SNO_TYPE CHECK (TYPE IN
        ('DRIVE_PUBLISHED', 'OFFER_SENT', 'OFFER_REOPENED', 'OFFER_WITHDRAWN', 'LETTER_VERIFIED', 'LETTER_REJECTED'))
);

CREATE INDEX IX_SNO_REGDNO ON STUDENT_NOTIFICATION (REGDNO, READ_AT);
CREATE INDEX IX_SNO_DRIVE ON STUDENT_NOTIFICATION (DRIVE_ID);
