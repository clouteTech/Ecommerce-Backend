-- PDF step 23: sellers are settled only after the return window. Days an item is held after delivery before it can be commissioned.
INSERT INTO system_configurations (config_key, config_value, category, value_type, requires_approval)
VALUES ('settlement.hold_days', '7', 'OTHER', 'NUMBER', false)
ON CONFLICT (config_key) DO NOTHING;
