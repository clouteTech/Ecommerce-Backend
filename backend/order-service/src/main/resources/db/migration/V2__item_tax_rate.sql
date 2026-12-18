-- PDF step 16: each order line records the tax class and the rate that applied when the order was placed (so later rate changes never alter history).
ALTER TABLE order_items ADD COLUMN tax_class VARCHAR(30)  NOT NULL DEFAULT 'STANDARD';
ALTER TABLE order_items ADD COLUMN tax_rate  NUMERIC(5,2) NOT NULL DEFAULT 0;
-- orders placed before this migration were all taxed at the then-only rate of 18%
UPDATE order_items SET tax_rate = 18.00 WHERE tax_amount > 0;
