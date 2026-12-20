--liquibase formatted sql

--changeset demo:001-index-commandes
CREATE INDEX idx_orders_customer ON orders (customer_id);

--changeset demo:002-reference
ALTER TABLE orders ADD COLUMN reference varchar(30) NOT NULL;

--changeset demo:003-lien-facture
ALTER TABLE invoice ADD CONSTRAINT fk_invoice_order FOREIGN KEY (order_id) REFERENCES orders (id);

--changeset demo:004-renommage
ALTER TABLE customer RENAME COLUMN mail TO email;

--changeset demo:005-index-statut runInTransaction:false
CREATE INDEX CONCURRENTLY idx_orders_status ON orders (status);
