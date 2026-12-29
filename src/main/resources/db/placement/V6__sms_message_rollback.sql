-- Rollback of V6__sms_message_create.sql. Turn SMS off first (app.sms.enabled=false) and restart the backend.
-- WARNING: permanently deletes the record of all text messages.
DROP TABLE SMS_MESSAGE;
