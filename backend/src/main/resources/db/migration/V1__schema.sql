CREATE TABLE IF NOT EXISTS meta (
    key TEXT PRIMARY KEY,
    value TEXT
);

CREATE TABLE IF NOT EXISTS users (
    id BIGSERIAL PRIMARY KEY,
    username TEXT UNIQUE NOT NULL,
    password_hash TEXT NOT NULL,
    display_name TEXT NOT NULL DEFAULT '',
    role TEXT NOT NULL DEFAULT 'sales',
    phone TEXT DEFAULT '',
    active SMALLINT NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS sessions (
    token TEXT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS settings (
    key TEXT PRIMARY KEY,
    value TEXT
);

CREATE TABLE IF NOT EXISTS companies (
    id BIGSERIAL PRIMARY KEY,
    name TEXT NOT NULL,
    short_name TEXT DEFAULT '',
    credit_code TEXT DEFAULT '',
    legal_person TEXT DEFAULT '',
    legal_person_title TEXT DEFAULT '法定代表人',
    reg_capital TEXT DEFAULT '',
    founded_date TEXT DEFAULT '',
    address TEXT DEFAULT '',
    postcode TEXT DEFAULT '',
    phone TEXT DEFAULT '',
    fax TEXT DEFAULT '',
    email TEXT DEFAULT '',
    bank_name TEXT DEFAULT '',
    bank_account_note TEXT DEFAULT '',
    contact_person TEXT DEFAULT '',
    contact_phone TEXT DEFAULT '',
    business_scope TEXT DEFAULT '',
    intro TEXT DEFAULT '',
    is_sme SMALLINT DEFAULT 1,
    annual_revenue_wan DOUBLE PRECISION,
    staff_count INTEGER,
    industries TEXT DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS library_items (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL,
    category TEXT NOT NULL,
    name TEXT NOT NULL,
    number TEXT DEFAULT '',
    issuer TEXT DEFAULT '',
    level TEXT DEFAULT '',
    valid_from TEXT DEFAULT '',
    valid_to TEXT DEFAULT '',
    tags TEXT DEFAULT '',
    content TEXT DEFAULT '',
    data_json TEXT DEFAULT '{}',
    file_ids TEXT DEFAULT '[]',
    created_by BIGINT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_library_company ON library_items(company_id, category);

CREATE TABLE IF NOT EXISTS files (
    id BIGSERIAL PRIMARY KEY,
    filename TEXT NOT NULL,
    stored_path TEXT NOT NULL,
    mime TEXT DEFAULT '',
    size BIGINT DEFAULT 0,
    sha256 TEXT DEFAULT '',
    kind TEXT DEFAULT '',
    uploaded_by BIGINT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS sources (
    id BIGSERIAL PRIMARY KEY,
    name TEXT NOT NULL,
    type TEXT NOT NULL,
    config_json TEXT NOT NULL DEFAULT '{}',
    enabled SMALLINT NOT NULL DEFAULT 1,
    description TEXT DEFAULT '',
    last_run_at TEXT,
    last_status TEXT DEFAULT '',
    last_message TEXT DEFAULT '',
    paused_until TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS crawl_runs (
    id BIGSERIAL PRIMARY KEY,
    source_id BIGINT,
    started_at TEXT NOT NULL,
    finished_at TEXT,
    status TEXT DEFAULT 'running',
    list_count INTEGER DEFAULT 0,
    new_count INTEGER DEFAULT 0,
    detail_count INTEGER DEFAULT 0,
    request_count INTEGER DEFAULT 0,
    message TEXT DEFAULT ''
);

CREATE TABLE IF NOT EXISTS notices (
    id BIGSERIAL PRIMARY KEY,
    source_id BIGINT,
    source_name TEXT DEFAULT '',
    url TEXT UNIQUE NOT NULL,
    title TEXT NOT NULL,
    notice_type TEXT DEFAULT 'other',
    type_label TEXT DEFAULT '',
    publish_time TEXT DEFAULT '',
    region TEXT DEFAULT '',
    purchaser TEXT DEFAULT '',
    agency TEXT DEFAULT '',
    category TEXT DEFAULT '',
    project_no TEXT DEFAULT '',
    project_name TEXT DEFAULT '',
    budget DOUBLE PRECISION,
    deadline TEXT DEFAULT '',
    open_time TEXT DEFAULT '',
    doc_get_end TEXT DEFAULT '',
    bond_text TEXT DEFAULT '',
    joint_venture TEXT DEFAULT '',
    sme_only SMALLINT DEFAULT 0,
    qualification_text TEXT DEFAULT '',
    content_text TEXT DEFAULT '',
    detail_fetched SMALLINT DEFAULT 0,
    attachments_json TEXT DEFAULT '[]',
    winners_json TEXT DEFAULT '[]',
    award_amount DOUBLE PRECISION,
    ai_summary_json TEXT DEFAULT '',
    simhash TEXT DEFAULT '',
    dup_of BIGINT,
    snapshot_sha256 TEXT DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_notices_publish ON notices(publish_time);
CREATE INDEX IF NOT EXISTS idx_notices_type ON notices(notice_type);
CREATE INDEX IF NOT EXISTS idx_notices_purchaser ON notices(purchaser);
CREATE INDEX IF NOT EXISTS idx_notices_projectno ON notices(project_no);

CREATE TABLE IF NOT EXISTS subscriptions (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL,
    name TEXT NOT NULL,
    keywords_include TEXT DEFAULT '',
    keywords_exclude TEXT DEFAULT '',
    regions TEXT DEFAULT '',
    categories TEXT DEFAULT '',
    notice_types TEXT DEFAULT 'tender',
    budget_min DOUBLE PRECISION,
    budget_max DOUBLE PRECISION,
    purchaser_keywords TEXT DEFAULT '',
    enabled SMALLINT NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS matches (
    id BIGSERIAL PRIMARY KEY,
    notice_id BIGINT NOT NULL,
    company_id BIGINT NOT NULL,
    subscription_id BIGINT,
    score DOUBLE PRECISION DEFAULT 0,
    level TEXT DEFAULT '待评估',
    level_by TEXT DEFAULT 'rule',
    reasons_json TEXT DEFAULT '[]',
    missing_json TEXT DEFAULT '[]',
    keyword_hits TEXT DEFAULT '',
    status TEXT DEFAULT 'new',
    assigned_to BIGINT,
    notified SMALLINT DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE(notice_id, company_id)
);
CREATE INDEX IF NOT EXISTS idx_matches_company ON matches(company_id, status);

CREATE TABLE IF NOT EXISTS projects (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL,
    notice_id BIGINT,
    name TEXT NOT NULL,
    project_no TEXT DEFAULT '',
    purchaser TEXT DEFAULT '',
    agency TEXT DEFAULT '',
    region TEXT DEFAULT '',
    category TEXT DEFAULT '',
    budget DOUBLE PRECISION,
    status TEXT NOT NULL DEFAULT 'preparing',
    owner_id BIGINT,
    signup_deadline TEXT DEFAULT '',
    clarify_deadline TEXT DEFAULT '',
    deadline TEXT DEFAULT '',
    open_time TEXT DEFAULT '',
    bond_amount DOUBLE PRECISION,
    bond_deadline TEXT DEFAULT '',
    bond_status TEXT DEFAULT 'none',
    bond_paid_at TEXT DEFAULT '',
    bond_refunded_at TEXT DEFAULT '',
    platform_name TEXT DEFAULT '',
    platform_account_id BIGINT,
    ca_holder TEXT DEFAULT '',
    submit_method TEXT DEFAULT 'electronic',
    submitted_at TEXT DEFAULT '',
    receipt_file_ids TEXT DEFAULT '[]',
    bid_amount DOUBLE PRECISION,
    result TEXT DEFAULT '',
    result_amount DOUBLE PRECISION,
    winner TEXT DEFAULT '',
    our_score DOUBLE PRECISION,
    result_note TEXT DEFAULT '',
    result_notice_id BIGINT,
    note TEXT DEFAULT '',
    created_by BIGINT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS project_events (
    id BIGSERIAL PRIMARY KEY,
    project_id BIGINT NOT NULL,
    user_id BIGINT,
    action TEXT NOT NULL,
    comment TEXT DEFAULT '',
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS tender_docs (
    id BIGSERIAL PRIMARY KEY,
    project_id BIGINT NOT NULL,
    file_id BIGINT,
    filename TEXT DEFAULT '',
    text_chars INTEGER DEFAULT 0,
    pages INTEGER DEFAULT 0,
    text_path TEXT DEFAULT '',
    warning TEXT DEFAULT '',
    analysis_json TEXT DEFAULT '',
    analysis_by TEXT DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS bid_docs (
    id BIGSERIAL PRIMARY KEY,
    project_id BIGINT NOT NULL,
    title TEXT NOT NULL,
    status TEXT DEFAULT 'draft',
    price_json TEXT DEFAULT '{}',
    settings_json TEXT DEFAULT '{}',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS bid_sections (
    id BIGSERIAL PRIMARY KEY,
    doc_id BIGINT NOT NULL,
    order_no DOUBLE PRECISION NOT NULL DEFAULT 0,
    level INTEGER NOT NULL DEFAULT 1,
    title TEXT NOT NULL,
    kind TEXT NOT NULL DEFAULT 'text',
    form_key TEXT DEFAULT '',
    requirement TEXT DEFAULT '',
    content TEXT DEFAULT '',
    refs_json TEXT DEFAULT '[]',
    ai_generated SMALLINT DEFAULT 0,
    reviewed SMALLINT DEFAULT 0,
    updated_by BIGINT,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_sections_doc ON bid_sections(doc_id, order_no);

CREATE TABLE IF NOT EXISTS section_versions (
    id BIGSERIAL PRIMARY KEY,
    section_id BIGINT NOT NULL,
    content TEXT,
    note TEXT DEFAULT '',
    user_id BIGINT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS checks (
    id BIGSERIAL PRIMARY KEY,
    doc_id BIGINT NOT NULL,
    summary TEXT DEFAULT '',
    result_json TEXT NOT NULL,
    created_by BIGINT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS platform_accounts (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL,
    platform_name TEXT NOT NULL,
    url TEXT DEFAULT '',
    account_name TEXT DEFAULT '',
    registered SMALLINT DEFAULT 1,
    ca_type TEXT DEFAULT '',
    ca_holder TEXT DEFAULT '',
    ca_expire TEXT DEFAULT '',
    note TEXT DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS notifications (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT,
    kind TEXT DEFAULT 'info',
    title TEXT NOT NULL,
    body TEXT DEFAULT '',
    link TEXT DEFAULT '',
    dedup_key TEXT UNIQUE,
    read SMALLINT DEFAULT 0,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS jobs (
    id BIGSERIAL PRIMARY KEY,
    kind TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'running',
    progress INTEGER DEFAULT 0,
    total INTEGER DEFAULT 0,
    message TEXT DEFAULT '',
    result_json TEXT DEFAULT '',
    created_by BIGINT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS ai_usage (
    id BIGSERIAL PRIMARY KEY,
    feature TEXT DEFAULT '',
    provider TEXT DEFAULT '',
    model TEXT DEFAULT '',
    prompt_tokens INTEGER DEFAULT 0,
    completion_tokens INTEGER DEFAULT 0,
    ok SMALLINT DEFAULT 1,
    error TEXT DEFAULT '',
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT,
    username TEXT DEFAULT '',
    action TEXT NOT NULL,
    target TEXT DEFAULT '',
    detail TEXT DEFAULT '',
    created_at TEXT NOT NULL
);

INSERT INTO meta(key, value) VALUES ('schema_version', '1') ON CONFLICT (key) DO NOTHING;
