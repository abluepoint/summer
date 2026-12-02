ALTER TABLE summer_personal_identity_verification
    ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    ADD COLUMN revision BIGINT NOT NULL DEFAULT 1,
    ADD COLUMN reviewed_at TIMESTAMP(6),
    ADD COLUMN reviewer VARCHAR(128),
    ADD COLUMN review_reason VARCHAR(500),
    ADD COLUMN legal_name VARCHAR(200),
    ADD COLUMN identity_birth_date DATE,
    ADD COLUMN identity_number CHAR(18),
    ADD COLUMN identity_address VARCHAR(500);

CREATE TABLE summer_personal_identity_review_event (
    account_id BIGINT NOT NULL,
    submission_revision BIGINT NOT NULL,
    decision VARCHAR(16) NOT NULL,
    reviewer VARCHAR(128) NOT NULL,
    reviewed_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (account_id, submission_revision),
    CONSTRAINT fk_personal_identity_review_account FOREIGN KEY (account_id)
        REFERENCES summer_auth_user(id)
);
