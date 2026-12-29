-- =============================================================================
-- SMS record: one row per student and text message.
--
-- * Adds one new table. No existing table or value is changed.
-- * Must be reviewed and run by the DBA / IT team BEFORE SMS is turned on (app.sms.enabled=true).
--   While SMS is off, the backend starts and works without it. If SMS is on and this table is missing,
--   nothing is texted and an error is logged; in-app notifications are not affected.
-- * Only the last 4 digits of a phone number are kept.
-- * There is no foreign key to DRIVES or STUDENT: the record of what was sent (and paid for) stays.
-- * Works on Oracle 11g. Rollback: V6__sms_message_rollback.sql
--
-- STATUS
--   QUEUED      waiting to be sent
--   SENDING     being sent now; if it stays like this, the backend stopped in the middle and it may have been sent
--   ACCEPTED    taken by Twispire. This does NOT mean it was delivered
--   REJECTED    refused by Twispire, see RESPONSE
--   BAD_NUMBER  refused by Twispire because of the phone number
--   UNKNOWN     no clear answer, so it may have been sent. Never sent again automatically
--   NOT_SENT    skipped: too many failures in a row, or the backend stopped
--   NO_PHONE    the student has no usable mobile number in the ERP
--   MOCKED      development mode, nothing was sent
-- =============================================================================

CREATE TABLE SMS_MESSAGE (
    BATCH_ID        VARCHAR2(36)         NOT NULL,
    REGDNO          VARCHAR2(255)        NOT NULL,
    EVENT           VARCHAR2(30)         NOT NULL,
    DRIVE_ID        NUMBER(19)           NOT NULL,
    TEMPLATE        VARCHAR2(10)         NOT NULL,
    PHONE_LAST4     VARCHAR2(4),
    STATUS          VARCHAR2(12)         NOT NULL,
    TRANSACTION_ID  VARCHAR2(60),
    PARTS           NUMBER(3),
    RESPONSE        VARCHAR2(300 CHAR),
    CREATED_AT      TIMESTAMP(6)         NOT NULL,
    SUBMITTED_AT    TIMESTAMP(6),
    CONSTRAINT PK_SMS_MESSAGE PRIMARY KEY (BATCH_ID, REGDNO),
    CONSTRAINT CK_SMS_STATUS CHECK (STATUS IN
        ('QUEUED', 'SENDING', 'ACCEPTED', 'REJECTED', 'BAD_NUMBER', 'UNKNOWN', 'NOT_SENT', 'NO_PHONE', 'MOCKED'))
);

CREATE INDEX IX_SMS_DRIVE ON SMS_MESSAGE (DRIVE_ID, CREATED_AT);
