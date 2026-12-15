-- Historical enterprise_id is the customer/tenant key. Existing enterprise customers keep their IDs.
ALTER TABLE summer_enterprise
    ADD COLUMN personal_account_id BIGINT NULL,
    ADD CONSTRAINT uk_customer_tenant UNIQUE (enterprise_id),
    ADD CONSTRAINT uk_customer_account UNIQUE (personal_account_id),
    ADD CONSTRAINT fk_customer_account FOREIGN KEY (personal_account_id) REFERENCES summer_auth_user(id);
