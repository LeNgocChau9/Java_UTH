"""
Schema DDL sanitization for privacy-preserving Text-to-SQL.
Ensures only non-sensitive CREATE TABLE / CREATE VIEW definitions reach LLM prompts,
stripping all INSERT seed statements, comments, DO $$ blocks, secrets, and operational tables.
"""

import re
from typing import Optional

SENSITIVE_TABLES = frozenset({
    "users",
    "password_reset_tokens",
    "password_reset_requests",
    "github_connections",
    "ci_tokens",
    "external_integrations",
    "admin_settings",
    "audit_logs",
    "user_notification_preferences",
    "chat_conversations",
    "chat_messages",
    "chat_message_queue",
    "notifications",
})

SENSITIVE_COLUMN_RE = re.compile(
    r"\b(password|password_hash|new_password_temp|secret|secret_configured|"
    r"token_hash|token_prefix|access_token|access_token_encrypted|refresh_token|"
    r"api_key|private_key|setting_value|config_json|payload_json|ip_address|salt|"
    r"embedding(?:\s+vector)?)\b",
    re.IGNORECASE,
)

DEFAULT_SANITIZED_SCHEMA_DDL = """CREATE TABLE IF NOT EXISTS workspaces (
    workspace_id bigserial NOT NULL,
    name character varying(150) NOT NULL,
    slug character varying(150) NOT NULL,
    owner_id bigint NOT NULL,
    created_at timestamp with time zone,
    updated_at timestamp with time zone
);

CREATE TABLE IF NOT EXISTS v_member_directory (
    user_id bigint NOT NULL,
    full_name character varying(150) NOT NULL,
    email character varying(255) NOT NULL,
    status character varying(50) NOT NULL,
    workspace_id bigint,
    github_username character varying(100),
    role_name character varying(50),
    created_at timestamp with time zone
);

CREATE TABLE IF NOT EXISTS repositories (
    repository_id bigserial NOT NULL,
    workspace_id bigint NOT NULL,
    github_repo_id bigint NOT NULL,
    repo_name character varying(150) NOT NULL,
    repo_full_name character varying(255) NOT NULL,
    default_branch character varying(100) NOT NULL,
    is_active boolean NOT NULL,
    auto_doc_enabled boolean NOT NULL,
    last_synced_at timestamp with time zone,
    created_at timestamp with time zone,
    updated_at timestamp with time zone
);

CREATE TABLE IF NOT EXISTS pull_requests (
    pr_id bigserial NOT NULL,
    repository_id bigint NOT NULL,
    github_pr_id bigint NOT NULL,
    pr_number integer NOT NULL,
    title character varying(500) NOT NULL,
    head_branch character varying(150) NOT NULL,
    base_branch character varying(150) NOT NULL,
    state character varying(50) NOT NULL,
    author_username character varying(100),
    created_at timestamp with time zone,
    updated_at timestamp with time zone
);

CREATE TABLE IF NOT EXISTS commits (
    commit_id bigserial NOT NULL,
    repository_id bigint NOT NULL,
    commit_hash character varying(64) NOT NULL,
    author_name character varying(150) NOT NULL,
    commit_message text NOT NULL,
    committed_at timestamp with time zone NOT NULL,
    pr_id bigint,
    created_at timestamp with time zone
);

CREATE TABLE IF NOT EXISTS code_entities (
    entity_id bigserial NOT NULL,
    repository_id bigint NOT NULL,
    file_path character varying(500) NOT NULL,
    entity_type character varying(50) NOT NULL,
    class_name character varying(255),
    method_name character varying(255),
    signature text,
    return_type character varying(150),
    parameters text,
    start_line integer,
    end_line integer,
    commit_hash character varying(64) NOT NULL,
    doc_status character varying(50) NOT NULL,
    created_at timestamp with time zone,
    updated_at timestamp with time zone
);

CREATE TABLE IF NOT EXISTS doc_templates (
    id bigserial NOT NULL,
    workspace_id bigint,
    name character varying(150) NOT NULL,
    type character varying(50) NOT NULL,
    is_default boolean NOT NULL,
    created_at timestamp with time zone NOT NULL
);

CREATE TABLE IF NOT EXISTS doc_collections (
    id bigserial NOT NULL,
    workspace_id bigint NOT NULL,
    name character varying(255) NOT NULL,
    description text,
    module_tag character varying(150),
    created_at timestamp without time zone,
    updated_at timestamp without time zone
);

CREATE TABLE IF NOT EXISTS documents (
    doc_id bigserial NOT NULL,
    collection_id bigint,
    repo_id bigint NOT NULL,
    title character varying(255) NOT NULL,
    target_path character varying(500),
    status character varying(50),
    current_version integer,
    template_id bigint,
    source_commit character varying(64),
    source_type character varying(50),
    created_at timestamp without time zone,
    updated_at timestamp without time zone
);

CREATE TABLE IF NOT EXISTS document_versions (
    version_id bigserial NOT NULL,
    doc_id bigint NOT NULL,
    version_num integer NOT NULL,
    actor_role character varying(50),
    trigger_type character varying(100),
    commit_hash character varying(256),
    created_at timestamp without time zone,
    published_at timestamp without time zone
);

CREATE TABLE IF NOT EXISTS reviews (
    review_id bigserial NOT NULL,
    doc_id bigint,
    version_id bigint,
    reviewer character varying(100) NOT NULL,
    general_comment text,
    result character varying(50),
    created_at timestamp without time zone
);

CREATE TABLE IF NOT EXISTS review_comments (
    comment_id bigserial NOT NULL,
    review_id bigint,
    doc_id bigint,
    text_segment character varying(255),
    detailed_comment text NOT NULL,
    status character varying(20),
    author_role character varying(50),
    created_at timestamp without time zone,
    updated_at timestamp without time zone
);

CREATE TABLE IF NOT EXISTS drift_alerts (
    alert_id bigserial NOT NULL,
    repo_id bigint NOT NULL,
    pr_number integer,
    file_path character varying(500) NOT NULL,
    severity character varying(50) NOT NULL,
    status character varying(50) NOT NULL,
    document_id bigint,
    method_name character varying(255),
    change_type character varying(100),
    draft_version_id bigint,
    created_at timestamp with time zone,
    resolved_at timestamp with time zone
);

CREATE TABLE IF NOT EXISTS document_change_alerts (
    alert_id bigserial NOT NULL,
    document_id bigint,
    repository_id bigint NOT NULL,
    classification character varying(30) NOT NULL,
    severity character varying(20) NOT NULL,
    status character varying(30) NOT NULL,
    source_commit character varying(64),
    source_pr_id bigint,
    details text,
    draft_version_id bigint,
    created_at timestamp with time zone NOT NULL,
    resolved_at timestamp with time zone
);

CREATE OR REPLACE VIEW v_unified_drift_alerts AS
SELECT
    source_origin,
    alert_id,
    document_id,
    repository_id,
    classification,
    severity,
    status,
    source_commit,
    source_pr_id,
    details,
    draft_version_id,
    created_at,
    resolved_at
FROM document_change_alerts;

CREATE TABLE IF NOT EXISTS doc_code_links (
    link_id bigserial NOT NULL,
    document_id bigint NOT NULL,
    entity_id bigint,
    file_path character varying(500) NOT NULL,
    class_name character varying(255),
    method_name character varying(255),
    created_at timestamp with time zone
);

CREATE TABLE IF NOT EXISTS changelogs (
    id bigserial NOT NULL,
    document_id bigint NOT NULL,
    version_id bigint,
    actor_id bigint,
    actor_role character varying(50),
    change_summary text NOT NULL,
    created_at timestamp with time zone NOT NULL
);

CREATE TABLE IF NOT EXISTS knowledge_chunks (
    chunk_id bigserial NOT NULL,
    repository_id bigint,
    document_id bigint,
    source_path character varying(500) NOT NULL,
    content text NOT NULL,
    commit_hash character varying(64),
    created_at timestamp with time zone NOT NULL
);"""

_DO_BLOCK_RE = re.compile(r"(?is)\bDO\s+\$\$[\s\S]*?\bEND\s+\$\$\s*;?")
_BLOCK_COMMENT_RE = re.compile(r"/\*[\s\S]*?\*/")
_LINE_COMMENT_RE = re.compile(r"--[^\r\n]*")
_COLLATE_RE = re.compile(r'\s+COLLATE\s+pg_catalog\."default"', re.IGNORECASE)
_CREATE_HEADER_RE = re.compile(
    r"^(?:CREATE\s+(?:OR\s+REPLACE\s+)?(?:TABLE|VIEW)\s+(?:IF\s+NOT\s+EXISTS\s+)?)"
    r"([a-zA-Z0-9_\".]+)",
    re.IGNORECASE,
)


def _split_sql_statements(sql_text: str) -> list[str]:
    statements: list[str] = []
    buf: list[str] = []
    in_quote = False
    i = 0
    length = len(sql_text)
    while i < length:
        ch = sql_text[i]
        if ch == "'":
            buf.append(ch)
            if in_quote and i + 1 < length and sql_text[i + 1] == "'":
                buf.append("'")
                i += 2
                continue
            in_quote = not in_quote
        elif ch == ";" and not in_quote:
            stmt = "".join(buf).strip()
            if stmt:
                statements.append(stmt)
            buf = []
        else:
            buf.append(ch)
        i += 1
    tail = "".join(buf).strip()
    if tail:
        statements.append(tail)
    return statements


def _normalize_table_name(raw_name: str) -> str:
    clean = raw_name.strip().replace('"', "")
    if "." in clean:
        clean = clean.split(".")[-1]
    return clean.lower()


def _strip_sensitive_columns_from_create_table(stmt: str) -> str:
    open_idx = stmt.find("(")
    close_idx = stmt.rfind(")")
    if open_idx < 0 or close_idx <= open_idx:
        return stmt

    header = stmt[: open_idx + 1]
    body = stmt[open_idx + 1 : close_idx]
    footer = stmt[close_idx:]

    kept_lines: list[str] = []
    for raw_line in body.splitlines():
        stripped = raw_line.strip()
        if not stripped:
            continue
        if SENSITIVE_COLUMN_RE.search(stripped):
            continue
        kept_lines.append(raw_line)

    # Fix trailing comma on the last remaining item inside CREATE TABLE (...)
    if kept_lines:
        for idx in range(len(kept_lines) - 1, -1, -1):
            line = kept_lines[idx].rstrip()
            if line.endswith(","):
                kept_lines[idx] = line[:-1]
            break

    return header + "\n" + "\n".join(kept_lines) + "\n" + footer


def sanitize_schema_ddl(raw_ddl: Optional[str]) -> str:
    """Return schema-only DDL with all seed INSERTs, comments, secrets, and sensitive tables removed."""
    if not raw_ddl or not raw_ddl.strip():
        return DEFAULT_SANITIZED_SCHEMA_DDL

    cleaned = _BLOCK_COMMENT_RE.sub("", raw_ddl)
    cleaned = _LINE_COMMENT_RE.sub("", cleaned)
    cleaned = _DO_BLOCK_RE.sub("", cleaned)
    cleaned = _COLLATE_RE.sub("", cleaned)

    kept_statements: list[str] = []
    for stmt in _split_sql_statements(cleaned):
        match = _CREATE_HEADER_RE.match(stmt.strip())
        if not match:
            continue
        table_name = _normalize_table_name(match.group(1))
        if table_name in SENSITIVE_TABLES:
            continue
        normalized_stmt = re.sub(r"\bpublic\.", "", stmt.strip(), flags=re.IGNORECASE)
        if re.match(r"^CREATE\s+TABLE\b", normalized_stmt, re.IGNORECASE):
            normalized_stmt = _strip_sensitive_columns_from_create_table(normalized_stmt)
        kept_statements.append(normalized_stmt + ";")

    if not kept_statements:
        return DEFAULT_SANITIZED_SCHEMA_DDL

    return "\n\n".join(kept_statements)
