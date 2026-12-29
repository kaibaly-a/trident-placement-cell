-- =============================================================================
-- Edit drive: drive date, history of changes, and "drive updated" notifications.
--
-- * Adds one empty column to DRIVES and one to STUDENT_NOTIFICATION, one table and one sequence.
--   No existing value is changed. Existing drives show no drive date until the TPO enters one.
-- * Replaces the check on STUDENT_NOTIFICATION.TYPE (created in V4) to allow one more value.
-- * Must be reviewed and run by the DBA / IT team BEFORE the new backend is started
--   (spring.jpa.hibernate.ddl-auto=validate checks these objects). Run V4 first.
-- * The backend version before this change also works with these objects in place.
-- * Works on Oracle 11g. Rollback: V5__drive_edit_rollback.sql
-- =============================================================================

ALTER TABLE DRIVES ADD (DRIVE_DATE DATE);

ALTER TABLE STUDENT_NOTIFICATION ADD (DETAIL VARCHAR2(1000 CHAR));
ALTER TABLE STUDENT_NOTIFICATION DROP CONSTRAINT CK_SNO_TYPE;
ALTER TABLE STUDENT_NOTIFICATION ADD CONSTRAINT CK_SNO_TYPE CHECK (TYPE IN
    ('DRIVE_PUBLISHED', 'DRIVE_UPDATED', 'OFFER_SENT', 'OFFER_REOPENED', 'OFFER_WITHDRAWN',
     'LETTER_VERIFIED', 'LETTER_REJECTED'));

CREATE SEQUENCE SEQ_DRIVE_CHANGE START WITH 1 INCREMENT BY 1 NOCACHE;

-- Append-only: one row per changed field. The portal has no function to change or delete these rows.
CREATE TABLE DRIVE_CHANGE (
    CHANGE_ID    NUMBER(19)           NOT NULL,
    DRIVE_ID     NUMBER(19)           NOT NULL,
    FIELD_NAME   VARCHAR2(60)         NOT NULL,
    OLD_VALUE    VARCHAR2(1000 CHAR),
    NEW_VALUE    VARCHAR2(1000 CHAR),
    ACTOR        VARCHAR2(255)        NOT NULL,
    CREATED_AT   TIMESTAMP(6)         NOT NULL,
    CONSTRAINT PK_DRIVE_CHANGE PRIMARY KEY (CHANGE_ID),
    -- A drive can be deleted only while it has no applications; its history goes with it.
    CONSTRAINT FK_DCH_DRIVE FOREIGN KEY (DRIVE_ID) REFERENCES DRIVES (ID) ON DELETE CASCADE
);

CREATE INDEX IX_DCH_DRIVE ON DRIVE_CHANGE (DRIVE_ID, CREATED_AT);
