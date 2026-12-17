CREATE TABLE summer_family (
    family_id VARCHAR(64) PRIMARY KEY,
    name VARCHAR(80) NOT NULL,
    status VARCHAR(32) NOT NULL,
    version BIGINT NOT NULL,
    transfer_to VARCHAR(64),
    transfer_until TIMESTAMP(6),
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT ck_family_status CHECK (status IN ('ACTIVE','DISSOLVED')),
    CONSTRAINT ck_family_transfer CHECK ((transfer_to IS NULL) = (transfer_until IS NULL))
);

ALTER TABLE summer_customer
    DROP CHECK ck_customer_owner,
    ADD COLUMN family_id VARCHAR(64) NULL,
    ADD CONSTRAINT uk_customer_family UNIQUE (family_id),
    ADD CONSTRAINT fk_customer_family FOREIGN KEY (family_id) REFERENCES summer_family(family_id),
    ADD CONSTRAINT ck_customer_subject CHECK (
        (customer_type='PERSONAL' AND personal_account_id IS NOT NULL AND enterprise_id IS NULL AND family_id IS NULL)
        OR (customer_type='ENTERPRISE' AND enterprise_id IS NOT NULL AND personal_account_id IS NULL AND family_id IS NULL)
        OR (customer_type='FAMILY' AND family_id IS NOT NULL AND enterprise_id IS NULL AND personal_account_id IS NULL)
    );

CREATE TABLE summer_family_invitation (
    invitation_id VARCHAR(64) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    inviter_id VARCHAR(64) NOT NULL,
    account_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_family_inviter FOREIGN KEY (tenant_id,inviter_id) REFERENCES summer_tenant_member(tenant_id,member_id),
    CONSTRAINT fk_family_invitee FOREIGN KEY (account_id) REFERENCES summer_auth_user(id),
    INDEX ix_family_inbox (account_id,status,expires_at),
    INDEX ix_family_pending (tenant_id,status,account_id)
);
