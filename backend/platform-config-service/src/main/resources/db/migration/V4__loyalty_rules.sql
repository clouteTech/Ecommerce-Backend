-- Loyalty programme rules (read live by loyalty-service). Points are earned on delivered orders after the hold period.
INSERT INTO system_configurations (config_key, config_value, category, value_type, requires_approval) VALUES
 ('loyalty.points_per_100', '5',    'OTHER', 'NUMBER', false),
 ('loyalty.hold_days',      '7',    'OTHER', 'NUMBER', false),
 ('loyalty.expiry_days',    '365',  'OTHER', 'NUMBER', false),
 ('loyalty.silver_points',  '1000', 'OTHER', 'NUMBER', false),
 ('loyalty.gold_points',    '5000', 'OTHER', 'NUMBER', false)
ON CONFLICT (config_key) DO NOTHING;
