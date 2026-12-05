CREATE TABLE employer_board_poll_window (
    board_identity text PRIMARY KEY CHECK (board_identity ~ '^(greenhouse|lever_global|lever_eu|ashby):[a-z0-9][a-z0-9_-]{0,63}$'),
    next_at timestamptz NOT NULL,
    last_attempted_at timestamptz NOT NULL,
    last_success_at timestamptz,
    rotation_offset integer NOT NULL DEFAULT 0 CHECK (rotation_offset >= 0)
);

CREATE TABLE employer_origin_poll_window (
    origin text PRIMARY KEY CHECK (origin IN ('GREENHOUSE', 'LEVER_GLOBAL', 'LEVER_EU', 'ASHBY')),
    next_at timestamptz NOT NULL
);
