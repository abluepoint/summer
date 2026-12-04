CREATE TABLE summer_mail_sender_settings (
    id INT PRIMARY KEY CHECK (id = 1),
    display_name VARCHAR(100) NOT NULL,
    version BIGINT NOT NULL
);

INSERT INTO summer_mail_sender_settings (id, display_name, version) VALUES (1, '', 1);
