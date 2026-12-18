-- 'PARTIALLY_REFUNDED' (18 chars) did not fit VARCHAR(12), so partial refunds failed.
ALTER TABLE payments ALTER COLUMN status TYPE VARCHAR(20);
