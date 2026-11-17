-- Typo-tolerant product search (GET /api/products?q=). Searches product name and category name only.
-- pg_trgm is a trusted extension (PostgreSQL 13+), so the database owner may create it.
CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- gin_trgm_ops serves both ILIKE prefix/word matching and the trigram word-similarity operator (<%).
CREATE INDEX idx_product_name_trgm ON product USING gin (name gin_trgm_ops);
CREATE INDEX idx_category_name_trgm ON category USING gin (name gin_trgm_ops);
