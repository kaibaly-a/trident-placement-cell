-- =============================================================================
-- Placed Students: offer and joining tracking for selected applications.
--
-- * Additive only: new tables, sequences and indexes. Does NOT alter or update any
--   existing table. No rows are inserted: existing selections appear in the portal
--   as "Offer not recorded" until the TPO records the offer.
-- * Must be reviewed and run by the DBA / IT team BEFORE the new backend is started
--   (spring.jpa.hibernate.ddl-auto=validate checks that these tables exist).
-- * Works on Oracle 11g. Needs only applications(ID) and STUDENT(REGDNO).
-- * Rollback: V2__placement_offer_rollback.sql (drops only these objects).
--
-- "Placed" itself is NOT stored here. It stays what the portal already uses:
-- a student with at least one application in status APPROVED.
-- =============================================================================

CREATE SEQUENCE SEQ_PLACEMENT_OFFER START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE SEQ_PLACEMENT_OFFER_DOC START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE SEQ_PLACEMENT_OFFER_AUDIT START WITH 1 INCREMENT BY 1 NOCACHE;

-- One offer per selected application. Company, role and on/off-campus source are read
-- from the drive and are not copied here.
CREATE TABLE PLACEMENT_OFFER (
    OFFER_ID               NUMBER(19)          NOT NULL,
    APPLICATION_ID         NUMBER(19)          NOT NULL,
    REGDNO                 VARCHAR2(255)       NOT NULL,
    OFFER_STATUS           VARCHAR2(20)        NOT NULL,
    JOINING_STATUS         VARCHAR2(20)        DEFAULT 'PENDING' NOT NULL,
    EMPLOYMENT_TYPE        VARCHAR2(50),
    WORK_LOCATION          VARCHAR2(255 CHAR),
    ANNUAL_CTC             NUMBER(6,2),
    SELECTION_DATE         DATE,
    OFFER_RELEASE_DATE     DATE,
    RESPONSE_DATE          DATE,
    EXPECTED_JOINING_DATE  DATE,
    ACTUAL_JOINING_DATE    DATE,
    FOLLOW_UP_DATE         DATE,
    NOTES                  VARCHAR2(1000 CHAR),
    VERIFIED_AT            TIMESTAMP(6),
    VERIFIED_BY            VARCHAR2(255),
    CREATED_AT             TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,
    CREATED_BY             VARCHAR2(255)       NOT NULL,
    UPDATED_AT             TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,
    UPDATED_BY             VARCHAR2(255)       NOT NULL,
    ROW_VERSION            NUMBER(19)          DEFAULT 0 NOT NULL,
    CONSTRAINT PK_PLACEMENT_OFFER PRIMARY KEY (OFFER_ID),
    CONSTRAINT UQ_PO_APPLICATION UNIQUE (APPLICATION_ID),
    CONSTRAINT FK_PO_APPLICATION FOREIGN KEY (APPLICATION_ID) REFERENCES applications (ID),
    CONSTRAINT FK_PO_STUDENT FOREIGN KEY (REGDNO) REFERENCES STUDENT (REGDNO),
    CONSTRAINT CK_PO_OFFER_STATUS CHECK (OFFER_STATUS IN
        ('RECEIVED', 'PENDING_RESPONSE', 'ACCEPTED', 'DECLINED', 'WITHDRAWN')),
    CONSTRAINT CK_PO_JOINING_STATUS CHECK (JOINING_STATUS IN
        ('PENDING', 'JOINED', 'DELAYED', 'DID_NOT_JOIN')),
    CONSTRAINT CK_PO_CTC CHECK (ANNUAL_CTC > 0),
    -- Only an accepted offer can be verified, and only an accepted offer can move past "pending".
    CONSTRAINT CK_PO_VERIFIED CHECK (VERIFIED_AT IS NULL OR OFFER_STATUS = 'ACCEPTED'),
    CONSTRAINT CK_PO_JOINING CHECK (JOINING_STATUS = 'PENDING' OR OFFER_STATUS = 'ACCEPTED'),
    CONSTRAINT CK_PO_JOINED_DATE CHECK (JOINING_STATUS <> 'JOINED' OR ACTUAL_JOINING_DATE IS NOT NULL)
);

-- A student has at most ONE accepted offer: that one is the final offer.
CREATE UNIQUE INDEX UX_PO_ONE_ACCEPTED ON PLACEMENT_OFFER (
    CASE WHEN OFFER_STATUS = 'ACCEPTED' THEN REGDNO END
);
CREATE INDEX IX_PO_REGDNO ON PLACEMENT_OFFER (REGDNO);

-- Offer letters and joining confirmations (metadata only; the file is in private storage).
-- Separate from PLACEMENT_STUDENT_DOCUMENT, whose rows the student can list and delete.
CREATE TABLE PLACEMENT_OFFER_DOCUMENT (
    DOCUMENT_ID          NUMBER(19)          NOT NULL,
    OFFER_ID             NUMBER(19)          NOT NULL,
    DOCUMENT_TYPE        VARCHAR2(30)        NOT NULL,
    ORIGINAL_FILE_NAME   VARCHAR2(255)       NOT NULL,
    STORAGE_PROVIDER     VARCHAR2(20)        NOT NULL,
    STORAGE_KEY          VARCHAR2(500)       NOT NULL,
    CONTENT_TYPE         VARCHAR2(100)       NOT NULL,
    FILE_SIZE            NUMBER(19)          NOT NULL,
    CHECKSUM_SHA256      VARCHAR2(64)        NOT NULL,
    VERIFICATION_STATUS  VARCHAR2(20)        DEFAULT 'PENDING' NOT NULL,
    VERIFICATION_NOTE    VARCHAR2(500 CHAR),
    VERIFIED_AT          TIMESTAMP(6),
    VERIFIED_BY          VARCHAR2(255),
    UPLOADED_AT          TIMESTAMP(6)        DEFAULT SYSTIMESTAMP NOT NULL,
    UPLOADED_BY          VARCHAR2(255)       NOT NULL,
    DELETED_AT           TIMESTAMP(6),
    CONSTRAINT PK_PLACEMENT_OFFER_DOCUMENT PRIMARY KEY (DOCUMENT_ID),
    CONSTRAINT FK_POD_OFFER FOREIGN KEY (OFFER_ID) REFERENCES PLACEMENT_OFFER (OFFER_ID),
    CONSTRAINT CK_POD_TYPE CHECK (DOCUMENT_TYPE IN ('OFFER_LETTER', 'JOINING_CONFIRMATION')),
    CONSTRAINT CK_POD_VERIFICATION CHECK (VERIFICATION_STATUS IN ('PENDING', 'VERIFIED', 'REJECTED')),
    CONSTRAINT CK_POD_SIZE CHECK (FILE_SIZE > 0),
    CONSTRAINT UQ_POD_STORAGE_KEY UNIQUE (STORAGE_KEY)
);

CREATE INDEX IX_POD_OFFER ON PLACEMENT_OFFER_DOCUMENT (OFFER_ID, DELETED_AT);

-- At most one current document of each type per offer; replaced rows keep DELETED_AT set.
CREATE UNIQUE INDEX UX_POD_ONE_ACTIVE ON PLACEMENT_OFFER_DOCUMENT (
    CASE WHEN DELETED_AT IS NULL THEN OFFER_ID END,
    CASE WHEN DELETED_AT IS NULL THEN DOCUMENT_TYPE END
);

-- Append-only history. The portal has no function to change or delete these rows.
CREATE TABLE PLACEMENT_OFFER_AUDIT (
    AUDIT_ID     NUMBER(19)           NOT NULL,
    OFFER_ID     NUMBER(19)           NOT NULL,
    ACTION       VARCHAR2(40)         NOT NULL,
    FIELD_NAME   VARCHAR2(60),
    OLD_VALUE    VARCHAR2(1000 CHAR),
    NEW_VALUE    VARCHAR2(1000 CHAR),
    REASON       VARCHAR2(500 CHAR),
    ACTOR        VARCHAR2(255)        NOT NULL,
    CREATED_AT   TIMESTAMP(6)         DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT PK_PLACEMENT_OFFER_AUDIT PRIMARY KEY (AUDIT_ID),
    CONSTRAINT FK_POA_OFFER FOREIGN KEY (OFFER_ID) REFERENCES PLACEMENT_OFFER (OFFER_ID)
);

CREATE INDEX IX_POA_OFFER ON PLACEMENT_OFFER_AUDIT (OFFER_ID, CREATED_AT);
