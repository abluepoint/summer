CREATE TABLE summer_login_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    login_type VARCHAR(24) NOT NULL,
    username VARCHAR(128),
    login_address VARCHAR(64),
    browser VARCHAR(512),
    login_result VARCHAR(12) NOT NULL,
    login_date TIMESTAMP(6) NOT NULL
);

CREATE INDEX ix_summer_login_log_date ON summer_login_log (login_date, id);
CREATE INDEX ix_summer_login_log_result ON summer_login_log (login_result, login_date, id);
