SET LOCAL lock_timeout = '5s';

-- Klucz oferty, rewizja i ocena są już przypięte do notification_item.
ALTER TABLE notification_item ADD COLUMN recommendation jsonb;
