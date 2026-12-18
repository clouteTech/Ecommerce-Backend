-- A template code exists once per channel (EMAIL and IN_APP share a code).
ALTER TABLE notification_templates DROP CONSTRAINT IF EXISTS notification_templates_code_key;
ALTER TABLE notification_templates ADD CONSTRAINT uq_notification_templates_code_channel UNIQUE (code, channel);
