
CREATE TABLE IF NOT EXISTS app_user (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username VARCHAR(32) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    balance INTEGER NOT NULL DEFAULT 1000,
    last_refill_date DATE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_user_name CHECK (char_length(btrim(username)) BETWEEN 3 AND 32),
    CONSTRAINT ck_user_balance CHECK (balance >= 0)
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_app_user_username_lower ON app_user (lower(username));

CREATE TABLE IF NOT EXISTS game_table (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(60) NOT NULL UNIQUE,
    small_blind INTEGER NOT NULL,
    big_blind INTEGER NOT NULL,
    buy_in INTEGER NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT true,
    CONSTRAINT ck_table_blinds CHECK (small_blind > 0 AND big_blind > small_blind),
    CONSTRAINT ck_table_buy_in CHECK (buy_in >= big_blind)
);

CREATE INDEX IF NOT EXISTS ix_game_table_active ON game_table (id) WHERE is_active = true;

CREATE TABLE IF NOT EXISTS table_seat (
    table_id BIGINT NOT NULL REFERENCES game_table(id),
    seat_no SMALLINT NOT NULL,
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    stack INTEGER NOT NULL,
    joined_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    leave_after_hand BOOLEAN NOT NULL DEFAULT false,
    CONSTRAINT pk_table_seat PRIMARY KEY (table_id, seat_no),
    CONSTRAINT uq_table_seat_user UNIQUE (user_id),
    CONSTRAINT ck_seat_no CHECK (seat_no BETWEEN 1 AND 6),
    CONSTRAINT ck_seat_stack CHECK (stack >= 0)
);

CREATE TABLE IF NOT EXISTS poker_hand (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    table_id BIGINT NOT NULL REFERENCES game_table(id),
    dealer_seat SMALLINT NOT NULL,
    phase VARCHAR(12) NOT NULL DEFAULT 'PREFLOP',
    turn_seat SMALLINT,
    turn_deadline_at TIMESTAMPTZ,
    pot INTEGER NOT NULL DEFAULT 0,
    current_bet INTEGER NOT NULL DEFAULT 0,
    min_raise INTEGER NOT NULL DEFAULT 0,
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    CONSTRAINT ck_hand_dealer CHECK (dealer_seat BETWEEN 1 AND 6),
    CONSTRAINT ck_hand_turn CHECK (turn_seat IS NULL OR turn_seat BETWEEN 1 AND 6),
    CONSTRAINT ck_hand_phase CHECK (phase IN ('PREFLOP', 'FLOP', 'TURN', 'RIVER', 'SHOWDOWN', 'FINISHED')),
    CONSTRAINT ck_hand_chips CHECK (pot >= 0 AND current_bet >= 0 AND min_raise >= 0),
    CONSTRAINT ck_hand_dates CHECK (finished_at IS NULL OR finished_at >= started_at),
    CONSTRAINT ck_hand_finish CHECK ((phase = 'FINISHED') = (finished_at IS NOT NULL))
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_poker_hand_active_table ON poker_hand (table_id) WHERE finished_at IS NULL;
CREATE INDEX IF NOT EXISTS ix_poker_hand_table_finished ON poker_hand (table_id, finished_at DESC);

CREATE TABLE IF NOT EXISTS hand_player (
    hand_id BIGINT NOT NULL REFERENCES poker_hand(id),
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    seat_no SMALLINT NOT NULL,
    starting_stack INTEGER NOT NULL,
    contributed INTEGER NOT NULL DEFAULT 0,
    street_bet INTEGER NOT NULL DEFAULT 0,
    payout INTEGER NOT NULL DEFAULT 0,
    folded BOOLEAN NOT NULL DEFAULT false,
    all_in BOOLEAN NOT NULL DEFAULT false,
    CONSTRAINT pk_hand_player PRIMARY KEY (hand_id, user_id),
    CONSTRAINT uq_hand_player_seat UNIQUE (hand_id, seat_no),
    CONSTRAINT ck_hand_player_seat CHECK (seat_no BETWEEN 1 AND 6),
    CONSTRAINT ck_hand_player_chips CHECK (
        starting_stack > 0 AND contributed BETWEEN 0 AND starting_stack
        AND street_bet BETWEEN 0 AND contributed AND payout >= 0
    )
);

CREATE INDEX IF NOT EXISTS ix_hand_player_history ON hand_player (user_id, hand_id DESC);

CREATE TABLE IF NOT EXISTS hand_action (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    hand_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    street VARCHAR(8) NOT NULL,
    action_kind VARCHAR(12) NOT NULL,
    origin VARCHAR(8) NOT NULL DEFAULT 'PLAYER',
    amount INTEGER NOT NULL DEFAULT 0,
    acted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT fk_hand_action_player FOREIGN KEY (hand_id, user_id)
        REFERENCES hand_player (hand_id, user_id),
    CONSTRAINT ck_action_street CHECK (street IN ('PREFLOP', 'FLOP', 'TURN', 'RIVER')),
    CONSTRAINT ck_action_kind CHECK (action_kind IN
        ('SMALL_BLIND', 'BIG_BLIND', 'FOLD', 'CHECK', 'CALL', 'BET', 'RAISE')),
    CONSTRAINT ck_action_origin CHECK (origin IN ('PLAYER', 'SYSTEM')),
    CONSTRAINT ck_action_amount CHECK (
        (action_kind IN ('FOLD', 'CHECK') AND amount = 0)
        OR (action_kind NOT IN ('FOLD', 'CHECK') AND amount > 0)
    )
);

CREATE INDEX IF NOT EXISTS ix_hand_action_timeline ON hand_action (hand_id, id);

CREATE TABLE IF NOT EXISTS hand_card (
    hand_id BIGINT NOT NULL REFERENCES poker_hand(id),
    draw_position SMALLINT NOT NULL,
    card_code CHAR(2) NOT NULL,
    owner_user_id BIGINT,
    hole_position SMALLINT,
    board_position SMALLINT,
    CONSTRAINT pk_hand_card PRIMARY KEY (hand_id, draw_position),
    CONSTRAINT uq_hand_card_code UNIQUE (hand_id, card_code),
    CONSTRAINT fk_hand_card_player FOREIGN KEY (hand_id, owner_user_id)
        REFERENCES hand_player (hand_id, user_id),
    CONSTRAINT ck_card_draw_position CHECK (draw_position BETWEEN 1 AND 52),
    CONSTRAINT ck_card_code CHECK (card_code ~ '^[2-9TJQKA][SHDC]$'),
    CONSTRAINT ck_card_assignment CHECK (
        (owner_user_id IS NULL AND hole_position IS NULL AND board_position IS NULL)
        OR (owner_user_id IS NOT NULL AND hole_position IS NOT NULL
            AND hole_position BETWEEN 1 AND 2 AND board_position IS NULL)
        OR (owner_user_id IS NULL AND hole_position IS NULL
            AND board_position IS NOT NULL AND board_position BETWEEN 1 AND 5)
    )
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_hand_card_hole_slot ON hand_card (hand_id, owner_user_id, hole_position)
    WHERE owner_user_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_hand_card_board_slot ON hand_card (hand_id, board_position)
    WHERE board_position IS NOT NULL;


INSERT INTO game_table (name, small_blind, big_blind, buy_in)
VALUES
    ('Рыжий клубок', 10, 20, 200),
    ('Мур-мур', 10, 20, 200),
    ('Лунный кот', 25, 50, 500)
ON CONFLICT (name) DO NOTHING;
