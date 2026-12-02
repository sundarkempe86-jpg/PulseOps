CREATE TABLE workspace (
    id uuid PRIMARY KEY,
    name varchar(80) NOT NULL
);
CREATE TABLE account (
    id uuid PRIMARY KEY,
    workspace_id uuid NOT NULL REFERENCES workspace,
    email varchar(254) NOT NULL,
    password_hash text NOT NULL,
    role text NOT NULL CHECK (role IN ('OWNER', 'OPERATOR')),
    UNIQUE (workspace_id, email)
);
CREATE TABLE monitor (
    workspace_id uuid NOT NULL REFERENCES workspace,
    id uuid NOT NULL,
    name varchar(80) NOT NULL,
    url varchar(1000) NOT NULL,
    state text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'UP', 'DOWN')),
    failures int NOT NULL DEFAULT 0,
    next_check timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (workspace_id, id)
);
CREATE INDEX monitor_due ON monitor (next_check);
CREATE TABLE check_result (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    workspace_id uuid NOT NULL,
    monitor_id uuid NOT NULL,
    checked_at timestamptz NOT NULL DEFAULT now(),
    healthy boolean NOT NULL,
    latency_ms int NOT NULL,
    http_status int,
    FOREIGN KEY (workspace_id, monitor_id) REFERENCES monitor ON DELETE CASCADE
);
CREATE INDEX check_history ON check_result (workspace_id, checked_at DESC);
CREATE TABLE incident (
    workspace_id uuid NOT NULL,
    id uuid NOT NULL,
    monitor_id uuid NOT NULL,
    state text NOT NULL CHECK (state IN ('OPEN', 'ACKNOWLEDGED', 'RESOLVED')),
    opened_at timestamptz NOT NULL DEFAULT now(),
    acknowledged_at timestamptz,
    resolved_at timestamptz,
    PRIMARY KEY (workspace_id, id),
    FOREIGN KEY (workspace_id, monitor_id) REFERENCES monitor ON DELETE CASCADE
);
CREATE UNIQUE INDEX one_active_incident ON incident (workspace_id, monitor_id) WHERE state <> 'RESOLVED';
CREATE INDEX incident_history ON incident (workspace_id, opened_at DESC);
