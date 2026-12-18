-- PDF step 16: checkout requires the latest terms and privacy policy to be accepted. Switch off to place orders without the check.
INSERT INTO feature_flags (flag_key, description, enabled, rollout_percent)
VALUES ('terms_required_at_checkout', 'Require the latest terms and privacy policy to be accepted before an order is placed', true, 100)
ON CONFLICT (flag_key) DO NOTHING;
