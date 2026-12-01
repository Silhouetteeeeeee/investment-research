-- 账号、会话，以及把已有个人数据挂到初始主人（id = 1）名下。
-- 密码先写 PENDING，启动时由 APP_OWNER_PASSWORD 换成 BCrypt；迁移本身不放任何口令。

CREATE TABLE app_user (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    username TEXT NOT NULL COLLATE NOCASE,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('OWNER', 'USER')),
    failed_attempts INTEGER NOT NULL DEFAULT 0,
    locked_until INTEGER,
    created_at TEXT NOT NULL
);

CREATE UNIQUE INDEX idx_app_user_username ON app_user (username COLLATE NOCASE);

INSERT INTO app_user (id, username, password_hash, role, failed_attempts, created_at)
VALUES (1, 'owner', 'PENDING', 'OWNER', 0, strftime('%Y-%m-%dT%H:%M:%f', 'now'));

-- 会话令牌只存 SHA-256；过期时间是 epoch 毫秒，避免文本时间比大小出错。
CREATE TABLE user_session (
    token_hash TEXT PRIMARY KEY,
    user_id INTEGER NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    absolute_expires_at INTEGER NOT NULL,
    idle_expires_at INTEGER NOT NULL
);

CREATE INDEX idx_user_session_user ON user_session (user_id);

-- 对话：保留原 id，消息表仍用 conversation_id 关联。
CREATE TABLE conversation_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    title TEXT NOT NULL,
    primary_code TEXT NOT NULL DEFAULT '',
    primary_name TEXT NOT NULL DEFAULT '',
    companies TEXT NOT NULL DEFAULT '[]',
    usage_json TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    user_id INTEGER NOT NULL REFERENCES app_user (id)
);

INSERT INTO conversation_v15 (
    id, title, primary_code, primary_name, companies, usage_json, created_at, updated_at, user_id)
SELECT id, title, primary_code, primary_name, companies, usage_json, created_at, updated_at, 1
FROM conversation;

DROP TABLE conversation;
ALTER TABLE conversation_v15 RENAME TO conversation;
CREATE INDEX idx_conversation_user_updated ON conversation (user_id, updated_at);

-- 研究档案按 (用户, 公司) 分开。业务编号 F/H/G/Q/C 仍在每个用户自己的公司里递增。
CREATE TABLE company_memory_v15 (
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    last_reviewed_at TEXT,
    PRIMARY KEY (user_id, code)
);

INSERT INTO company_memory_v15 (user_id, code, name, created_at, updated_at, last_reviewed_at)
SELECT 1, code, name, created_at, updated_at, last_reviewed_at FROM company_memory;

CREATE TABLE memory_fact_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    code TEXT NOT NULL,
    fact_id TEXT NOT NULL,
    subject TEXT NOT NULL,
    fact_type TEXT NOT NULL,
    content TEXT NOT NULL,
    metrics_json TEXT NOT NULL DEFAULT '[]',
    report_period TEXT NOT NULL,
    published_at TEXT,
    source_id TEXT NOT NULL,
    source_label TEXT NOT NULL DEFAULT '',
    source_locator TEXT NOT NULL DEFAULT '',
    source_url TEXT NOT NULL DEFAULT '',
    verification_status TEXT NOT NULL DEFAULT '已核验',
    dedupe_key TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (user_id, code, fact_id),
    UNIQUE (user_id, code, dedupe_key)
);

INSERT INTO memory_fact_v15 (
    id, user_id, code, fact_id, subject, fact_type, content, metrics_json, report_period,
    published_at, source_id, source_label, source_locator, source_url, verification_status,
    dedupe_key, created_at, updated_at)
SELECT id, 1, code, fact_id, subject, fact_type, content, metrics_json, report_period,
    published_at, source_id, source_label, source_locator, source_url, verification_status,
    dedupe_key, created_at, updated_at
FROM memory_fact;

CREATE TABLE memory_hypothesis_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    code TEXT NOT NULL,
    hypothesis_id TEXT NOT NULL,
    statement TEXT NOT NULL,
    supporting_fact_ids_json TEXT NOT NULL DEFAULT '[]',
    assumptions TEXT NOT NULL DEFAULT '',
    confidence TEXT NOT NULL,
    verification_method TEXT NOT NULL,
    falsification_condition TEXT NOT NULL,
    status TEXT NOT NULL,
    next_review_date TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (user_id, code, hypothesis_id)
);

INSERT INTO memory_hypothesis_v15 (
    id, user_id, code, hypothesis_id, statement, supporting_fact_ids_json, assumptions,
    confidence, verification_method, falsification_condition, status, next_review_date,
    created_at, updated_at)
SELECT id, 1, code, hypothesis_id, statement, supporting_fact_ids_json, assumptions,
    confidence, verification_method, falsification_condition, status, next_review_date,
    created_at, updated_at
FROM memory_hypothesis;

CREATE TABLE memory_conclusion_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    code TEXT NOT NULL,
    conclusion_id TEXT NOT NULL,
    title TEXT NOT NULL,
    statement TEXT NOT NULL,
    status TEXT NOT NULL,
    confidence TEXT NOT NULL DEFAULT '',
    based_on_fact_ids_json TEXT NOT NULL DEFAULT '[]',
    based_on_hypothesis_ids_json TEXT NOT NULL DEFAULT '[]',
    last_change_id TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (user_id, code, conclusion_id)
);

INSERT INTO memory_conclusion_v15 (
    id, user_id, code, conclusion_id, title, statement, status, confidence,
    based_on_fact_ids_json, based_on_hypothesis_ids_json, last_change_id, created_at, updated_at)
SELECT id, 1, code, conclusion_id, title, statement, status, confidence,
    based_on_fact_ids_json, based_on_hypothesis_ids_json, last_change_id, created_at, updated_at
FROM memory_conclusion;

CREATE TABLE memory_question_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    code TEXT NOT NULL,
    question_id TEXT NOT NULL,
    question TEXT NOT NULL,
    importance TEXT NOT NULL,
    known_facts_json TEXT NOT NULL DEFAULT '[]',
    missing_evidence TEXT NOT NULL,
    next_action TEXT NOT NULL,
    resolution_criteria TEXT NOT NULL,
    related_hypothesis_ids_json TEXT NOT NULL DEFAULT '[]',
    status TEXT NOT NULL,
    last_checked_at TEXT,
    resolution_note TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (user_id, code, question_id)
);

INSERT INTO memory_question_v15 (
    id, user_id, code, question_id, question, importance, known_facts_json, missing_evidence,
    next_action, resolution_criteria, related_hypothesis_ids_json, status, last_checked_at,
    resolution_note, created_at, updated_at)
SELECT id, 1, code, question_id, question, importance, known_facts_json, missing_evidence,
    next_action, resolution_criteria, related_hypothesis_ids_json, status, last_checked_at,
    resolution_note, created_at, updated_at
FROM memory_question;

CREATE TABLE memory_change_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    code TEXT NOT NULL,
    change_id TEXT NOT NULL,
    from_conclusion_id TEXT NOT NULL,
    to_conclusion_id TEXT NOT NULL,
    operation TEXT NOT NULL,
    old_conclusion TEXT NOT NULL,
    new_conclusion TEXT NOT NULL,
    trigger_event TEXT NOT NULL,
    trigger_date TEXT NOT NULL,
    evidence_ids_json TEXT NOT NULL DEFAULT '[]',
    reason TEXT NOT NULL,
    impact TEXT NOT NULL,
    review_status TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    UNIQUE (user_id, code, change_id),
    FOREIGN KEY (user_id, code, from_conclusion_id)
        REFERENCES memory_conclusion_v15 (user_id, code, conclusion_id),
    FOREIGN KEY (user_id, code, to_conclusion_id)
        REFERENCES memory_conclusion_v15 (user_id, code, conclusion_id)
);

INSERT INTO memory_change_v15 (
    id, user_id, code, change_id, from_conclusion_id, to_conclusion_id, operation,
    old_conclusion, new_conclusion, trigger_event, trigger_date, evidence_ids_json,
    reason, impact, review_status, created_at)
SELECT id, 1, code, change_id, from_conclusion_id, to_conclusion_id, operation,
    old_conclusion, new_conclusion, trigger_event, trigger_date, evidence_ids_json,
    reason, impact, review_status, created_at
FROM memory_change;

DROP TRIGGER IF EXISTS memory_change_no_update;
DROP TRIGGER IF EXISTS memory_change_no_delete;
DROP TABLE memory_change;
DROP TABLE memory_question;
DROP TABLE memory_conclusion;
DROP TABLE memory_hypothesis;
DROP TABLE memory_fact;
DROP TABLE company_memory;

ALTER TABLE company_memory_v15 RENAME TO company_memory;
ALTER TABLE memory_fact_v15 RENAME TO memory_fact;
ALTER TABLE memory_hypothesis_v15 RENAME TO memory_hypothesis;
ALTER TABLE memory_conclusion_v15 RENAME TO memory_conclusion;
ALTER TABLE memory_question_v15 RENAME TO memory_question;
ALTER TABLE memory_change_v15 RENAME TO memory_change;

CREATE INDEX idx_fact_company ON memory_fact (user_id, code);
CREATE INDEX idx_hypothesis ON memory_hypothesis (user_id, code, status, next_review_date);
CREATE INDEX idx_conclusion ON memory_conclusion (user_id, code, status);
CREATE INDEX idx_question ON memory_question (user_id, code, status, importance);
CREATE INDEX idx_change ON memory_change (user_id, code);

-- 外键在改名后仍指向旧表名，SQLite 不会跟着改。重建变化表的约束。
CREATE TABLE memory_change_fk (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    code TEXT NOT NULL,
    change_id TEXT NOT NULL,
    from_conclusion_id TEXT NOT NULL,
    to_conclusion_id TEXT NOT NULL,
    operation TEXT NOT NULL,
    old_conclusion TEXT NOT NULL,
    new_conclusion TEXT NOT NULL,
    trigger_event TEXT NOT NULL,
    trigger_date TEXT NOT NULL,
    evidence_ids_json TEXT NOT NULL DEFAULT '[]',
    reason TEXT NOT NULL,
    impact TEXT NOT NULL,
    review_status TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    UNIQUE (user_id, code, change_id),
    FOREIGN KEY (user_id, code, from_conclusion_id)
        REFERENCES memory_conclusion (user_id, code, conclusion_id),
    FOREIGN KEY (user_id, code, to_conclusion_id)
        REFERENCES memory_conclusion (user_id, code, conclusion_id)
);

INSERT INTO memory_change_fk (
    id, user_id, code, change_id, from_conclusion_id, to_conclusion_id, operation,
    old_conclusion, new_conclusion, trigger_event, trigger_date, evidence_ids_json,
    reason, impact, review_status, created_at)
SELECT id, user_id, code, change_id, from_conclusion_id, to_conclusion_id, operation,
    old_conclusion, new_conclusion, trigger_event, trigger_date, evidence_ids_json,
    reason, impact, review_status, created_at
FROM memory_change;

DROP TABLE memory_change;
ALTER TABLE memory_change_fk RENAME TO memory_change;
CREATE INDEX idx_change ON memory_change (user_id, code);

CREATE TRIGGER memory_change_no_update
BEFORE UPDATE ON memory_change
BEGIN SELECT RAISE(ABORT, 'conclusion changes are append-only'); END;

CREATE TRIGGER memory_change_no_delete
BEFORE DELETE ON memory_change
BEGIN SELECT RAISE(ABORT, 'conclusion changes are append-only'); END;

-- 模拟盘从「全局一个账户」改成每人一个账户。子表保留原 id，计划条目仍指向原来的 plan_id。
CREATE TABLE trade_account_v15 (
    user_id INTEGER PRIMARY KEY REFERENCES app_user (id),
    initial_cents INTEGER NOT NULL,
    cash_cents INTEGER NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

INSERT INTO trade_account_v15 (user_id, initial_cents, cash_cents, created_at, updated_at)
SELECT 1, initial_cents, cash_cents, created_at, updated_at FROM trade_account;

CREATE TABLE trade_position_v15 (
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    shares INTEGER NOT NULL,
    avg_cost_cents INTEGER NOT NULL,
    opened_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (user_id, code)
);

INSERT INTO trade_position_v15 (user_id, code, name, shares, avg_cost_cents, opened_at, updated_at)
SELECT 1, code, name, shares, avg_cost_cents, opened_at, updated_at FROM trade_position;

CREATE TABLE trade_plan_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    trade_date TEXT NOT NULL,
    phase TEXT NOT NULL,
    version INTEGER NOT NULL,
    notes TEXT NOT NULL DEFAULT '',
    run_id TEXT,
    status TEXT NOT NULL,
    created_at TEXT NOT NULL,
    UNIQUE (user_id, trade_date, phase, version)
);

INSERT INTO trade_plan_v15 (
    id, user_id, trade_date, phase, version, notes, run_id, status, created_at)
SELECT id, 1, trade_date, phase, version, notes, run_id, status, created_at FROM trade_plan;

CREATE TABLE trade_plan_item_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    plan_id INTEGER NOT NULL,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    side TEXT NOT NULL,
    trigger_price_cents INTEGER,
    shares INTEGER NOT NULL,
    stop_loss_cents INTEGER,
    take_profit_cents INTEGER,
    reason TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL,
    source TEXT NOT NULL,
    filled_shares INTEGER NOT NULL DEFAULT 0,
    filled_price_cents INTEGER,
    order_id INTEGER,
    note TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

INSERT INTO trade_plan_item_v15 (
    id, user_id, plan_id, code, name, side, trigger_price_cents, shares, stop_loss_cents,
    take_profit_cents, reason, status, source, filled_shares, filled_price_cents, order_id,
    note, created_at, updated_at)
SELECT id, 1, plan_id, code, name, side, trigger_price_cents, shares, stop_loss_cents,
    take_profit_cents, reason, status, source, filled_shares, filled_price_cents, order_id,
    note, created_at, updated_at
FROM trade_plan_item;

CREATE TABLE trade_order_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    trade_date TEXT NOT NULL,
    plan_item_id INTEGER,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    side TEXT NOT NULL,
    price_cents INTEGER NOT NULL,
    shares INTEGER NOT NULL,
    amount_cents INTEGER NOT NULL,
    fee_cents INTEGER NOT NULL,
    tax_cents INTEGER NOT NULL,
    realized_pnl_cents INTEGER,
    reason TEXT NOT NULL DEFAULT '',
    quote_time TEXT NOT NULL,
    created_at TEXT NOT NULL
);

INSERT INTO trade_order_v15 (
    id, user_id, trade_date, plan_item_id, code, name, side, price_cents, shares, amount_cents,
    fee_cents, tax_cents, realized_pnl_cents, reason, quote_time, created_at)
SELECT id, 1, trade_date, plan_item_id, code, name, side, price_cents, shares, amount_cents,
    fee_cents, tax_cents, realized_pnl_cents, reason, quote_time, created_at
FROM trade_order;

CREATE TABLE trade_journal_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    trade_date TEXT NOT NULL,
    phase TEXT NOT NULL,
    text TEXT NOT NULL,
    run_id TEXT,
    created_at TEXT NOT NULL
);

INSERT INTO trade_journal_v15 (id, user_id, trade_date, phase, text, run_id, created_at)
SELECT id, 1, trade_date, phase, text, run_id, created_at FROM trade_journal;

CREATE TABLE trading_phase_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    trade_date TEXT NOT NULL,
    phase TEXT NOT NULL,
    status TEXT NOT NULL,
    started_at TEXT NOT NULL,
    finished_at TEXT,
    run_id TEXT,
    payload_json TEXT,
    error TEXT,
    UNIQUE (user_id, trade_date, phase)
);

INSERT INTO trading_phase_v15 (
    id, user_id, trade_date, phase, status, started_at, finished_at, run_id, payload_json, error)
SELECT id, 1, trade_date, phase, status, started_at, finished_at, run_id, payload_json, error
FROM trading_phase;

CREATE TABLE trading_tick_v15 (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    trade_date TEXT NOT NULL,
    checked_at TEXT NOT NULL,
    quotes_json TEXT NOT NULL,
    executed_json TEXT NOT NULL DEFAULT '[]',
    error TEXT
);

INSERT INTO trading_tick_v15 (id, user_id, trade_date, checked_at, quotes_json, executed_json, error)
SELECT id, 1, trade_date, checked_at, quotes_json, executed_json, error FROM trading_tick;

CREATE TABLE trading_equity_v15 (
    user_id INTEGER NOT NULL REFERENCES app_user (id),
    trade_date TEXT NOT NULL,
    cash_cents INTEGER NOT NULL,
    market_value_cents INTEGER NOT NULL,
    equity_cents INTEGER NOT NULL,
    day_pnl_cents INTEGER NOT NULL,
    prices_json TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY (user_id, trade_date)
);

INSERT INTO trading_equity_v15 (
    user_id, trade_date, cash_cents, market_value_cents, equity_cents, day_pnl_cents,
    prices_json, created_at)
SELECT 1, trade_date, cash_cents, market_value_cents, equity_cents, day_pnl_cents,
    prices_json, created_at
FROM trading_equity;

DROP TABLE trading_equity;
DROP TABLE trading_tick;
DROP TABLE trading_phase;
DROP TABLE trade_journal;
DROP TABLE trade_order;
DROP TABLE trade_plan_item;
DROP TABLE trade_plan;
DROP TABLE trade_position;
DROP TABLE trade_account;

ALTER TABLE trade_account_v15 RENAME TO trade_account;
ALTER TABLE trade_position_v15 RENAME TO trade_position;
ALTER TABLE trade_plan_v15 RENAME TO trade_plan;
ALTER TABLE trade_plan_item_v15 RENAME TO trade_plan_item;
ALTER TABLE trade_order_v15 RENAME TO trade_order;
ALTER TABLE trade_journal_v15 RENAME TO trade_journal;
ALTER TABLE trading_phase_v15 RENAME TO trading_phase;
ALTER TABLE trading_tick_v15 RENAME TO trading_tick;
ALTER TABLE trading_equity_v15 RENAME TO trading_equity;

CREATE INDEX idx_trade_plan_date ON trade_plan (user_id, trade_date);
CREATE INDEX idx_trade_plan_item_plan_status ON trade_plan_item (user_id, plan_id, status);
CREATE INDEX idx_trade_order_date ON trade_order (user_id, trade_date);
CREATE INDEX idx_trade_journal_date ON trade_journal (user_id, trade_date);
CREATE INDEX idx_trading_tick_date ON trading_tick (user_id, trade_date);

-- 上面插入了 app_user，sqlite_sequence 已经存在。改名后序号仍记着 _v15，挂回正式表名，避免下次插入从 1 开始撞主键。
UPDATE sqlite_sequence SET name = 'conversation' WHERE name = 'conversation_v15';
UPDATE sqlite_sequence SET name = 'memory_fact' WHERE name = 'memory_fact_v15';
UPDATE sqlite_sequence SET name = 'memory_hypothesis' WHERE name = 'memory_hypothesis_v15';
UPDATE sqlite_sequence SET name = 'memory_conclusion' WHERE name = 'memory_conclusion_v15';
UPDATE sqlite_sequence SET name = 'memory_question' WHERE name = 'memory_question_v15';
UPDATE sqlite_sequence SET name = 'memory_change' WHERE name = 'memory_change_v15';
UPDATE sqlite_sequence SET name = 'memory_change'
WHERE name = 'memory_change_fk'
  AND NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'memory_change');
DELETE FROM sqlite_sequence WHERE name = 'memory_change_fk';
UPDATE sqlite_sequence SET name = 'trade_plan' WHERE name = 'trade_plan_v15';
UPDATE sqlite_sequence SET name = 'trade_plan_item' WHERE name = 'trade_plan_item_v15';
UPDATE sqlite_sequence SET name = 'trade_order' WHERE name = 'trade_order_v15';
UPDATE sqlite_sequence SET name = 'trade_journal' WHERE name = 'trade_journal_v15';
UPDATE sqlite_sequence SET name = 'trading_phase' WHERE name = 'trading_phase_v15';
UPDATE sqlite_sequence SET name = 'trading_tick' WHERE name = 'trading_tick_v15';
