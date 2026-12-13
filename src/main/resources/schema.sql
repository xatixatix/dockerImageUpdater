CREATE TABLE IF NOT EXISTS docker_container_snapshot (
    id BIGSERIAL PRIMARY KEY,
    checked_at TIMESTAMPTZ NOT NULL,
    container_id VARCHAR(128) NOT NULL,
    container_name VARCHAR(255) NOT NULL,
    image VARCHAR(512) NOT NULL,
    current_tag VARCHAR(255),
    current_digest VARCHAR(255),
    newest_tag VARCHAR(255),
    newest_digest VARCHAR(255),
    update_status VARCHAR(32) NOT NULL,
    status VARCHAR(128),
    ports VARCHAR(512),
    created_at VARCHAR(128),
    registry_note VARCHAR(512)
);

CREATE INDEX IF NOT EXISTS idx_docker_container_snapshot_container
    ON docker_container_snapshot (container_id, id DESC);

CREATE INDEX IF NOT EXISTS idx_docker_container_snapshot_checked
    ON docker_container_snapshot (checked_at);

CREATE TABLE IF NOT EXISTS app_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    email_notifications BOOLEAN NOT NULL DEFAULT FALSE,
    email_address VARCHAR(320),
    smtp_host VARCHAR(255),
    smtp_port INTEGER NOT NULL DEFAULT 587,
    smtp_username VARCHAR(255),
    smtp_password VARCHAR(255),
    from_email VARCHAR(320),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO app_settings (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

CREATE TABLE IF NOT EXISTS docker_update_notification (
    image VARCHAR(512) NOT NULL,
    newest_digest VARCHAR(255) NOT NULL,
    newest_tag VARCHAR(255),
    notified_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (image, newest_digest)
);