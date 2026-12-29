-- Rollback of V4__student_notification_create.sql. Stop the new backend first.
-- WARNING: deletes every drive, offer and offer-letter notification. Round and final results
-- are in SHORTLIST_NOTIFICATIONS and are not affected.

DROP TABLE STUDENT_NOTIFICATION;
DROP SEQUENCE SEQ_STUDENT_NOTIFICATION;
