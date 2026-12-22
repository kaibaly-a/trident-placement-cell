-- =============================================================================
-- Student Profile enhancement: new placement-owned tables.
--
-- * Additive only: creates new tables, sequences and indexes. Does NOT alter or
--   update any existing ERP table (STUDENT, STUDENT_CAREER, ...).
-- * Must be reviewed and run by the DBA / IT team on the target schema BEFORE the
--   new backend is started (spring.jpa.hibernate.ddl-auto=validate checks them).
-- * Files themselves are NOT stored in Oracle: only metadata and a storage key.
-- * Rollback: V1__student_profile_rollback.sql (drops only these objects).
-- =============================================================================

CREATE SEQUENCE SEQ_PLACEMENT_SKILL START WITH 1 INCREMENT BY 1 NOCACHE;
CREATE SEQUENCE SEQ_PLACEMENT_DOCUMENT START WITH 1 INCREMENT BY 1 NOCACHE;

-- One row per student: student-maintained professional information.
-- Academic data (CGPA, 10th/12th, batch, branch) is NOT stored here; it is read
-- from the authoritative ERP / BPUT tables and is never editable by students.
CREATE TABLE PLACEMENT_STUDENT_PROFILE (
    REGDNO            VARCHAR2(255)  NOT NULL,
    CURRENT_LOCATION  VARCHAR2(120),
    LINKEDIN_URL      VARCHAR2(300),
    GITHUB_URL        VARCHAR2(300),
    PORTFOLIO_URL     VARCHAR2(300),
    PREFERRED_ROLE    VARCHAR2(120),
    CREATED_AT        TIMESTAMP(6)   DEFAULT SYSTIMESTAMP NOT NULL,
    UPDATED_AT        TIMESTAMP(6)   DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT PK_PLACEMENT_STUDENT_PROFILE PRIMARY KEY (REGDNO),
    CONSTRAINT FK_PSP_STUDENT FOREIGN KEY (REGDNO) REFERENCES STUDENT (REGDNO)
);

-- Skills, one row per skill. SKILL_KEY is the lower-case, single-spaced name and
-- prevents duplicates per student regardless of case or category.
CREATE TABLE PLACEMENT_STUDENT_SKILL (
    SKILL_ID    NUMBER(19)     NOT NULL,
    REGDNO      VARCHAR2(255)  NOT NULL,
    CATEGORY    VARCHAR2(20)   NOT NULL,
    SKILL_NAME  VARCHAR2(60)   NOT NULL,
    SKILL_KEY   VARCHAR2(60)   NOT NULL,
    CREATED_AT  TIMESTAMP(6)   DEFAULT SYSTIMESTAMP NOT NULL,
    UPDATED_AT  TIMESTAMP(6)   DEFAULT SYSTIMESTAMP NOT NULL,
    CONSTRAINT PK_PLACEMENT_STUDENT_SKILL PRIMARY KEY (SKILL_ID),
    CONSTRAINT FK_PSS_STUDENT FOREIGN KEY (REGDNO) REFERENCES STUDENT (REGDNO),
    CONSTRAINT CK_PSS_CATEGORY CHECK (CATEGORY IN ('TECHNICAL', 'SOFT')),
    CONSTRAINT UQ_PSS_STUDENT_SKILL UNIQUE (REGDNO, SKILL_KEY)
);

-- Uploaded documents (metadata only). DELETED_AT marks a replaced / deleted file.
CREATE TABLE PLACEMENT_STUDENT_DOCUMENT (
    DOCUMENT_ID         NUMBER(19)     NOT NULL,
    REGDNO              VARCHAR2(255)  NOT NULL,
    DOCUMENT_TYPE       VARCHAR2(20)   NOT NULL,
    TITLE               VARCHAR2(150),
    ORIGINAL_FILE_NAME  VARCHAR2(255)  NOT NULL,
    STORAGE_PROVIDER    VARCHAR2(20)   NOT NULL,
    STORAGE_KEY         VARCHAR2(500)  NOT NULL,
    CONTENT_TYPE        VARCHAR2(100)  NOT NULL,
    FILE_SIZE           NUMBER(19)     NOT NULL,
    CHECKSUM_SHA256     VARCHAR2(64)   NOT NULL,
    UPLOADED_AT         TIMESTAMP(6)   DEFAULT SYSTIMESTAMP NOT NULL,
    UPDATED_AT          TIMESTAMP(6)   DEFAULT SYSTIMESTAMP NOT NULL,
    DELETED_AT          TIMESTAMP(6),
    CONSTRAINT PK_PLACEMENT_STUDENT_DOCUMENT PRIMARY KEY (DOCUMENT_ID),
    CONSTRAINT FK_PSD_STUDENT FOREIGN KEY (REGDNO) REFERENCES STUDENT (REGDNO),
    CONSTRAINT CK_PSD_TYPE CHECK (DOCUMENT_TYPE IN ('RESUME', 'PROFILE_PHOTO', 'CERTIFICATE')),
    CONSTRAINT CK_PSD_SIZE CHECK (FILE_SIZE > 0),
    CONSTRAINT UQ_PSD_STORAGE_KEY UNIQUE (STORAGE_KEY)
);

CREATE INDEX IX_PSS_REGDNO ON PLACEMENT_STUDENT_SKILL (REGDNO);
CREATE INDEX IX_PSD_STUDENT_TYPE ON PLACEMENT_STUDENT_DOCUMENT (REGDNO, DOCUMENT_TYPE, DELETED_AT);

-- At most one active resume and one active profile photo per student.
-- Rows where both expressions are NULL (certificates, deleted rows) are not indexed.
CREATE UNIQUE INDEX UX_PSD_ONE_ACTIVE ON PLACEMENT_STUDENT_DOCUMENT (
    CASE WHEN DELETED_AT IS NULL AND DOCUMENT_TYPE IN ('RESUME', 'PROFILE_PHOTO') THEN REGDNO END,
    CASE WHEN DELETED_AT IS NULL AND DOCUMENT_TYPE IN ('RESUME', 'PROFILE_PHOTO') THEN DOCUMENT_TYPE END
);
