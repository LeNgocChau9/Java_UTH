-- LivingDocs Database DDL generated from ERD
BEGIN;

-- 1. Roles & Users & Workspaces (Core Multi-tenancy & Auth)
CREATE TABLE IF NOT EXISTS public.roles
(
    role_id bigserial NOT NULL,
    role_name character varying(50) COLLATE pg_catalog."default" NOT NULL,
    description character varying(255) COLLATE pg_catalog."default",
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT roles_pkey PRIMARY KEY (role_id),
    CONSTRAINT roles_role_name_key UNIQUE (role_name)
);

CREATE TABLE IF NOT EXISTS public.users
(
    user_id bigserial NOT NULL,
    email character varying(255) COLLATE pg_catalog."default" NOT NULL,
    password_hash character varying(255) COLLATE pg_catalog."default" NOT NULL,
    full_name character varying(150) COLLATE pg_catalog."default" NOT NULL,
    avatar_url text COLLATE pg_catalog."default",
    status character varying(50) COLLATE pg_catalog."default" NOT NULL DEFAULT 'ACTIVE'::character varying,
    workspace_id bigint,
    role_id bigint,
    github_user_id bigint,
    github_username character varying(100) COLLATE pg_catalog."default",
    rejection_reason text COLLATE pg_catalog."default",
    approved_by bigint,
    approved_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT users_pkey PRIMARY KEY (user_id),
    CONSTRAINT users_email_key UNIQUE (email)
);

CREATE TABLE IF NOT EXISTS public.workspaces
(
    workspace_id bigserial NOT NULL,
    name character varying(150) COLLATE pg_catalog."default" NOT NULL,
    slug character varying(150) COLLATE pg_catalog."default" NOT NULL,
    owner_id bigint NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT workspaces_pkey PRIMARY KEY (workspace_id),
    CONSTRAINT workspaces_slug_key UNIQUE (slug)
);

CREATE TABLE IF NOT EXISTS public.workspace_members
(
    workspace_id bigint NOT NULL,
    user_id bigint NOT NULL,
    role_id bigint NOT NULL,
    joined_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT workspace_members_pkey PRIMARY KEY (workspace_id, user_id)
);

CREATE TABLE IF NOT EXISTS public.password_reset_tokens
(
    token_id bigserial NOT NULL,
    user_id bigint NOT NULL,
    token_hash character varying(128) COLLATE pg_catalog."default" NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    used_at timestamp with time zone,
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT password_reset_tokens_pkey PRIMARY KEY (token_id),
    CONSTRAINT password_reset_tokens_token_hash_key UNIQUE (token_hash)
);

CREATE TABLE IF NOT EXISTS public.user_notification_preferences
(
    user_id bigint NOT NULL,
    email_enabled boolean NOT NULL DEFAULT true,
    github_enabled boolean NOT NULL DEFAULT true,
    review_enabled boolean NOT NULL DEFAULT true,
    document_enabled boolean NOT NULL DEFAULT true,
    updated_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT user_notification_preferences_pkey PRIMARY KEY (user_id)
);

-- 2. GitHub Connections & Repositories
CREATE TABLE IF NOT EXISTS public.github_connections
(
    connection_id bigserial NOT NULL,
    workspace_id bigint NOT NULL,
    user_id bigint NOT NULL,
    github_user_id bigint,
    github_username character varying(100) COLLATE pg_catalog."default" NOT NULL,
    access_token_encrypted text COLLATE pg_catalog."default" NOT NULL,
    token_scope character varying(255) COLLATE pg_catalog."default",
    token_expires_at timestamp with time zone,
    status character varying(50) COLLATE pg_catalog."default" NOT NULL DEFAULT 'CONNECTED'::character varying,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT github_connections_pkey PRIMARY KEY (connection_id),
    CONSTRAINT uk_gh_conn_workspace_user UNIQUE (workspace_id, user_id)
);

CREATE TABLE IF NOT EXISTS public.repositories
(
    repository_id bigserial NOT NULL,
    workspace_id bigint NOT NULL,
    connection_id bigint NOT NULL,
    github_repo_id bigint NOT NULL,
    repo_name character varying(150) COLLATE pg_catalog."default" NOT NULL,
    repo_full_name character varying(255) COLLATE pg_catalog."default" NOT NULL,
    default_branch character varying(100) COLLATE pg_catalog."default" NOT NULL DEFAULT 'main'::character varying,
    clone_url character varying(500) COLLATE pg_catalog."default",
    webhook_id bigint,
    is_active boolean NOT NULL DEFAULT true,
    auto_doc_enabled boolean NOT NULL DEFAULT true,
    last_synced_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT repositories_pkey PRIMARY KEY (repository_id),
    CONSTRAINT uk_repo_workspace_github_id UNIQUE (workspace_id, github_repo_id)
);

CREATE TABLE IF NOT EXISTS public.pull_requests
(
    pr_id bigserial NOT NULL,
    repository_id bigint NOT NULL,
    github_pr_id bigint NOT NULL,
    pr_number integer NOT NULL,
    title character varying(500) COLLATE pg_catalog."default" NOT NULL,
    head_branch character varying(150) COLLATE pg_catalog."default" NOT NULL,
    base_branch character varying(150) COLLATE pg_catalog."default" NOT NULL,
    head_commit_hash character varying(64) COLLATE pg_catalog."default" NOT NULL,
    base_commit_hash character varying(64) COLLATE pg_catalog."default" NOT NULL,
    state character varying(50) COLLATE pg_catalog."default" NOT NULL DEFAULT 'OPEN'::character varying,
    author_username character varying(100) COLLATE pg_catalog."default",
    github_created_at timestamp with time zone,
    github_updated_at timestamp with time zone,
    github_closed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pull_requests_pkey PRIMARY KEY (pr_id),
    CONSTRAINT uk_pr_repo_number UNIQUE (repository_id, pr_number)
);

CREATE TABLE IF NOT EXISTS public.commits
(
    commit_id bigserial NOT NULL,
    repository_id bigint NOT NULL,
    commit_hash character varying(64) COLLATE pg_catalog."default" NOT NULL,
    author_name character varying(150) COLLATE pg_catalog."default" NOT NULL,
    author_email character varying(255) COLLATE pg_catalog."default",
    commit_message text COLLATE pg_catalog."default" NOT NULL,
    committed_at timestamp with time zone NOT NULL,
    pr_id bigint,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT commits_pkey PRIMARY KEY (commit_id),
    CONSTRAINT uk_commit_repo_hash UNIQUE (repository_id, commit_hash)
);

CREATE TABLE IF NOT EXISTS public.code_entities
(
    entity_id bigserial NOT NULL,
    repository_id bigint NOT NULL,
    file_path character varying(500) COLLATE pg_catalog."default" NOT NULL,
    entity_type character varying(50) COLLATE pg_catalog."default" NOT NULL,
    class_name character varying(255) COLLATE pg_catalog."default",
    method_name character varying(255) COLLATE pg_catalog."default",
    signature text COLLATE pg_catalog."default",
    return_type character varying(150) COLLATE pg_catalog."default",
    parameters text COLLATE pg_catalog."default",
    start_line integer,
    end_line integer,
    commit_hash character varying(64) COLLATE pg_catalog."default" NOT NULL,
    doc_status character varying(50) COLLATE pg_catalog."default" NOT NULL DEFAULT 'UNDOCUMENTED'::character varying,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT code_entities_pkey PRIMARY KEY (entity_id)
);

-- 3. Templates & Collections
CREATE TABLE IF NOT EXISTS public.doc_templates
(
    id bigserial NOT NULL,
    workspace_id bigint,
    name character varying(150) COLLATE pg_catalog."default" NOT NULL,
    type character varying(50) COLLATE pg_catalog."default" NOT NULL,
    structure_json jsonb NOT NULL,
    is_default boolean NOT NULL DEFAULT false,
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT doc_templates_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS public.document_template_versions
(
    version_id bigserial NOT NULL,
    template_id bigint NOT NULL,
    version_num integer NOT NULL,
    structure_json jsonb NOT NULL,
    rules_json jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_by bigint,
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT document_template_versions_pkey PRIMARY KEY (version_id),
    CONSTRAINT document_template_versions_template_id_version_num_key UNIQUE (template_id, version_num)
);

CREATE TABLE IF NOT EXISTS public.doc_collections
(
    id bigserial NOT NULL,
    workspace_id bigint NOT NULL DEFAULT 1,
    name character varying(255) COLLATE pg_catalog."default" NOT NULL,
    description text COLLATE pg_catalog."default",
    created_at timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    owner_id bigint,
    default_template_id bigint,
    module_tag character varying(150) COLLATE pg_catalog."default",
    owner_name character varying(150) COLLATE pg_catalog."default",
    owner_email character varying(255) COLLATE pg_catalog."default",
    owner_role character varying(50) COLLATE pg_catalog."default",
    CONSTRAINT doc_collections_pkey PRIMARY KEY (id)
);

-- 4. Documents & Versions
CREATE TABLE IF NOT EXISTS public.documents
(
    doc_id bigserial NOT NULL,
    collection_id bigint,
    repo_id bigint NOT NULL,
    title character varying(255) COLLATE pg_catalog."default" NOT NULL,
    target_path character varying(500) COLLATE pg_catalog."default",
    status character varying(50) COLLATE pg_catalog."default" DEFAULT 'DRAFT'::character varying,
    current_version integer DEFAULT 1,
    created_at timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    template_id bigint,
    source_commit character varying(64) COLLATE pg_catalog."default",
    source_type character varying(50) COLLATE pg_catalog."default" DEFAULT 'MANUAL'::character varying,
    source_url character varying(1024) COLLATE pg_catalog."default",
    CONSTRAINT documents_pkey PRIMARY KEY (doc_id)
);

CREATE TABLE IF NOT EXISTS public.document_versions
(
    version_id bigserial NOT NULL,
    doc_id bigint NOT NULL,
    version_num integer NOT NULL,
    content text COLLATE pg_catalog."default",
    actor_role character varying(50) COLLATE pg_catalog."default",
    trigger_type character varying(100) COLLATE pg_catalog."default",
    hash character varying(256) COLLATE pg_catalog."default",
    prev_hash character varying(256) COLLATE pg_catalog."default",
    created_at timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    commit_hash character varying(256) COLLATE pg_catalog."default",
    commit_url character varying(1024) COLLATE pg_catalog."default",
    published_at timestamp without time zone,
    CONSTRAINT document_versions_pkey PRIMARY KEY (version_id)
);

-- 5. Reviews & Review Comments
CREATE TABLE IF NOT EXISTS public.reviews
(
    review_id bigserial NOT NULL,
    doc_id bigint,
    version_id bigint,
    reviewer character varying(100) COLLATE pg_catalog."default" NOT NULL,
    general_comment text COLLATE pg_catalog."default",
    result character varying(50) COLLATE pg_catalog."default" DEFAULT 'PENDING'::character varying,
    created_at timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT reviews_pkey PRIMARY KEY (review_id)
);

CREATE TABLE IF NOT EXISTS public.review_comments
(
    comment_id bigserial NOT NULL,
    review_id bigint,
    doc_id bigint,
    text_segment character varying(255) COLLATE pg_catalog."default",
    detailed_comment text COLLATE pg_catalog."default" NOT NULL,
    status character varying(20) COLLATE pg_catalog."default" DEFAULT 'OPEN'::character varying,
    author_email character varying(100) COLLATE pg_catalog."default",
    author_role character varying(50) COLLATE pg_catalog."default",
    created_at timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp without time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT review_comments_pkey PRIMARY KEY (comment_id)
);

-- 6. Alerts & Policies
CREATE TABLE IF NOT EXISTS public.ci_tokens
(
    token_id bigserial NOT NULL,
    workspace_id bigint NOT NULL DEFAULT 1,
    token_name character varying(100) NOT NULL,
    token_hash character varying(255) NOT NULL UNIQUE,
    token_prefix character varying(16) NOT NULL,
    created_by_user_id bigint,
    repository_id bigint,
    description text,
    is_revoked boolean NOT NULL DEFAULT false,
    expires_at timestamp with time zone,
    last_used_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ci_tokens_pkey PRIMARY KEY (token_id)
);

CREATE TABLE IF NOT EXISTS public.document_change_alerts
(
    alert_id bigserial NOT NULL,
    document_id bigint,
    repository_id bigint NOT NULL,
    classification character varying(30) COLLATE pg_catalog."default" NOT NULL DEFAULT 'SEMANTIC'::character varying,
    severity character varying(20) COLLATE pg_catalog."default" NOT NULL DEFAULT 'MEDIUM'::character varying,
    status character varying(30) COLLATE pg_catalog."default" NOT NULL DEFAULT 'OPEN'::character varying,
    source_commit character varying(64) COLLATE pg_catalog."default",
    source_pr_id bigint,
    details text COLLATE pg_catalog."default",
    draft_version_id bigint,
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    resolved_at timestamp with time zone,
    CONSTRAINT document_change_alerts_pkey PRIMARY KEY (alert_id)
);

CREATE TABLE IF NOT EXISTS public.drift_alerts
(
    alert_id bigserial NOT NULL,
    repo_id bigint NOT NULL,
    pr_number integer,
    file_path character varying(500) NOT NULL,
    severity character varying(50) NOT NULL DEFAULT 'MEDIUM',
    diff_snippet text,
    status character varying(50) NOT NULL DEFAULT 'OPEN',
    document_id bigint,
    method_name character varying(255),
    change_type character varying(100),
    draft_version_id bigint,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    resolved_at timestamp with time zone,
    CONSTRAINT drift_alerts_pkey PRIMARY KEY (alert_id)
);

-- View hợp nhất giữa 2 bảng drift_alerts (CI CLI) và document_change_alerts (Webhook/UI)
CREATE OR REPLACE VIEW public.v_unified_drift_alerts AS
SELECT
    'CI_CLI'::character varying(20) AS source_origin,
    da.alert_id AS alert_id,
    da.document_id AS document_id,
    da.repo_id AS repository_id,
    COALESCE(da.change_type, 'SIGNATURE')::character varying(30) AS classification,
    da.severity::character varying(20) AS severity,
    da.status::character varying(30) AS status,
    NULL::character varying(64) AS source_commit,
    da.pr_number::bigint AS source_pr_id,
    da.diff_snippet AS details,
    da.draft_version_id AS draft_version_id,
    da.created_at AS created_at,
    da.resolved_at AS resolved_at
FROM public.drift_alerts da
UNION ALL
SELECT
    'WEBHOOK_UI'::character varying(20) AS source_origin,
    dca.alert_id AS alert_id,
    dca.document_id AS document_id,
    dca.repository_id AS repository_id,
    dca.classification AS classification,
    dca.severity AS severity,
    dca.status AS status,
    dca.source_commit AS source_commit,
    dca.source_pr_id AS source_pr_id,
    dca.details AS details,
    dca.draft_version_id AS draft_version_id,
    dca.created_at AS created_at,
    dca.resolved_at AS resolved_at
FROM public.document_change_alerts dca;

CREATE TABLE IF NOT EXISTS public.document_change_policies
(
    policy_id bigserial NOT NULL,
    workspace_id bigint NOT NULL,
    repository_id bigint,
    module_pattern character varying(500) COLLATE pg_catalog."default",
    document_type character varying(100) COLLATE pg_catalog."default",
    threshold integer NOT NULL DEFAULT 1,
    auto_update_enabled boolean NOT NULL DEFAULT false,
    updated_by bigint,
    updated_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT document_change_policies_pkey PRIMARY KEY (policy_id)
);

CREATE TABLE IF NOT EXISTS public.document_update_policies
(
    policy_id bigserial NOT NULL,
    workspace_id bigint NOT NULL DEFAULT 1,
    document_type character varying(100) COLLATE pg_catalog."default" NOT NULL,
    trigger_commit boolean NOT NULL DEFAULT true,
    trigger_pull_request boolean NOT NULL DEFAULT true,
    trigger_merge boolean NOT NULL DEFAULT true,
    action character varying(40) COLLATE pg_catalog."default" NOT NULL DEFAULT 'REVIEW'::character varying,
    updated_by bigint,
    updated_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT document_update_policies_pkey PRIMARY KEY (policy_id),
    CONSTRAINT uk_doc_update_policy_workspace_type UNIQUE (workspace_id, document_type)
);

CREATE TABLE IF NOT EXISTS public.manager_approval_policies
(
    policy_id bigserial NOT NULL,
    workspace_id bigint NOT NULL DEFAULT 1,
    document_type character varying(100) COLLATE pg_catalog."default" NOT NULL,
    approval_required boolean NOT NULL DEFAULT true,
    merge_policy character varying(20) COLLATE pg_catalog."default" NOT NULL DEFAULT 'WARN'::character varying,
    tiers integer NOT NULL DEFAULT 2,
    description text COLLATE pg_catalog."default",
    updated_by bigint,
    updated_by_email character varying(255) COLLATE pg_catalog."default",
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT manager_approval_policies_pkey PRIMARY KEY (policy_id),
    CONSTRAINT uk_manager_policy_workspace_type UNIQUE (workspace_id, document_type)
);

CREATE TABLE IF NOT EXISTS public.manager_approval_delegations
(
    delegation_id bigserial NOT NULL,
    workspace_id bigint NOT NULL DEFAULT 1,
    delegator_id bigint,
    delegate_id bigint,
    delegator_name character varying(150) COLLATE pg_catalog."default",
    delegator_email character varying(255) COLLATE pg_catalog."default",
    delegatee_name character varying(150) COLLATE pg_catalog."default",
    delegatee_email character varying(255) COLLATE pg_catalog."default",
    active boolean NOT NULL DEFAULT true,
    starts_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ends_at timestamp with time zone,
    reason text COLLATE pg_catalog."default",
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT manager_approval_delegations_pkey PRIMARY KEY (delegation_id)
);

-- 7. Knowledge RAG & Integrations & Admin
-- Lưu ý: Kiểm tra pgvector trước khi dùng kiểu vector
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS public.knowledge_chunks
(
    chunk_id bigserial NOT NULL,
    repository_id bigint,
    document_id bigint,
    source_path character varying(500) COLLATE pg_catalog."default" NOT NULL,
    content text COLLATE pg_catalog."default" NOT NULL,
    commit_hash character varying(64) COLLATE pg_catalog."default",
    embedding vector(768),
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT knowledge_chunks_pkey PRIMARY KEY (chunk_id)
);

CREATE TABLE IF NOT EXISTS public.external_integrations
(
    integration_id bigserial NOT NULL,
    provider character varying(50) COLLATE pg_catalog."default" NOT NULL,
    workspace_id bigint,
    enabled boolean NOT NULL DEFAULT false,
    config_json jsonb NOT NULL DEFAULT '{}'::jsonb,
    secret_configured boolean NOT NULL DEFAULT false,
    updated_by bigint,
    updated_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT external_integrations_pkey PRIMARY KEY (integration_id),
    CONSTRAINT external_integrations_provider_workspace_id_key UNIQUE (provider, workspace_id)
);

CREATE TABLE IF NOT EXISTS public.supported_languages
(
    language_code character varying(50) COLLATE pg_catalog."default" NOT NULL,
    display_name character varying(100) COLLATE pg_catalog."default" NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    updated_by bigint,
    updated_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT supported_languages_pkey PRIMARY KEY (language_code)
);

CREATE TABLE IF NOT EXISTS public.admin_settings
(
    setting_key character varying(150) COLLATE pg_catalog."default" NOT NULL,
    setting_value jsonb NOT NULL DEFAULT '{}'::jsonb,
    updated_by bigint,
    updated_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT admin_settings_pkey PRIMARY KEY (setting_key)
);

CREATE TABLE IF NOT EXISTS public.audit_logs
(
    log_id bigserial NOT NULL,
    workspace_id bigint,
    user_id bigint,
    action character varying(100) COLLATE pg_catalog."default" NOT NULL,
    resource_type character varying(100) COLLATE pg_catalog."default" NOT NULL,
    resource_id character varying(100) COLLATE pg_catalog."default",
    detail text COLLATE pg_catalog."default",
    ip_address character varying(45) COLLATE pg_catalog."default",
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT audit_logs_pkey PRIMARY KEY (log_id)
);

CREATE TABLE IF NOT EXISTS public.jobs
(
    job_id bigserial NOT NULL,
    workspace_id bigint,
    type character varying(100) COLLATE pg_catalog."default" NOT NULL,
    payload_json text COLLATE pg_catalog."default" NOT NULL DEFAULT '{}'::text,
    result_json text COLLATE pg_catalog."default",
    status character varying(50) COLLATE pg_catalog."default" NOT NULL DEFAULT 'QUEUED'::character varying,
    attempts integer NOT NULL DEFAULT 0,
    max_attempts integer NOT NULL DEFAULT 3,
    last_error text COLLATE pg_catalog."default",
    locked_at timestamp with time zone,
    next_retry_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT jobs_pkey PRIMARY KEY (job_id)
);

CREATE TABLE IF NOT EXISTS public.changelogs (
    id bigserial NOT NULL,
    document_id bigint NOT NULL,
    version_id bigint,
    actor_id bigint,
    actor_role character varying(50),
    change_summary text NOT NULL,
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT changelogs_pkey PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_changelogs_document_id ON public.changelogs(document_id);
CREATE INDEX IF NOT EXISTS idx_changelogs_created_at ON public.changelogs(created_at DESC);

CREATE TABLE IF NOT EXISTS public.password_reset_requests (
    request_id bigserial NOT NULL,
    user_id bigint NOT NULL,
    email character varying(255) NOT NULL,
    full_name character varying(150),
    status character varying(50) NOT NULL DEFAULT 'PENDING',
    new_password_temp character varying(255),
    resolved_by bigint,
    resolved_at timestamp with time zone,
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT password_reset_requests_pkey PRIMARY KEY (request_id)
);
CREATE INDEX IF NOT EXISTS idx_pwd_reset_user_id ON public.password_reset_requests(user_id);
CREATE INDEX IF NOT EXISTS idx_pwd_reset_status ON public.password_reset_requests(status);

CREATE TABLE IF NOT EXISTS public.doc_code_links (
    link_id bigserial NOT NULL,
    document_id bigint NOT NULL,
    entity_id bigint,
    file_path character varying(500) NOT NULL,
    class_name character varying(255),
    method_name character varying(255),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT doc_code_links_pkey PRIMARY KEY (link_id)
);
CREATE INDEX IF NOT EXISTS idx_doc_code_links_doc ON public.doc_code_links(document_id);
CREATE INDEX IF NOT EXISTS idx_doc_code_links_file ON public.doc_code_links(file_path);

CREATE TABLE IF NOT EXISTS public.webhook_deliveries (
    id bigserial NOT NULL,
    workspace_id bigint,
    delivery_id character varying(128),
    event_type character varying(64) NOT NULL,
    repository_id bigint,
    repo_full_name character varying(255),
    status character varying(32) NOT NULL,
    http_status integer NOT NULL DEFAULT 200,
    latency_ms bigint,
    payload_summary text,
    error_message text,
    delivered_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT webhook_deliveries_pkey PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_repo_time ON public.webhook_deliveries(repository_id, delivered_at DESC);
CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_delivered_at ON public.webhook_deliveries(delivered_at DESC);
CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_ws_time ON public.webhook_deliveries(workspace_id, delivered_at DESC);

-- Foreign Keys & Constraints
ALTER TABLE IF EXISTS public.admin_settings
    ADD CONSTRAINT admin_settings_updated_by_fkey FOREIGN KEY (updated_by)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.audit_logs
    ADD CONSTRAINT fk_audit_user FOREIGN KEY (user_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.code_entities
    ADD CONSTRAINT fk_entity_repository FOREIGN KEY (repository_id)
    REFERENCES public.repositories (repository_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.commits
    ADD CONSTRAINT fk_commit_pr FOREIGN KEY (pr_id)
    REFERENCES public.pull_requests (pr_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.commits
    ADD CONSTRAINT fk_commit_repository FOREIGN KEY (repository_id)
    REFERENCES public.repositories (repository_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.doc_collections
    ADD CONSTRAINT doc_collections_default_template_id_fkey FOREIGN KEY (default_template_id)
    REFERENCES public.doc_templates (id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.doc_collections
    ADD CONSTRAINT doc_collections_owner_id_fkey FOREIGN KEY (owner_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.document_change_alerts
    ADD CONSTRAINT document_change_alerts_document_id_fkey FOREIGN KEY (document_id)
    REFERENCES public.documents (doc_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.document_change_alerts
    ADD CONSTRAINT document_change_alerts_repository_id_fkey FOREIGN KEY (repository_id)
    REFERENCES public.repositories (repository_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.document_change_policies
    ADD CONSTRAINT document_change_policies_repository_id_fkey FOREIGN KEY (repository_id)
    REFERENCES public.repositories (repository_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS idx_change_policies_repository
    ON public.document_change_policies(repository_id);

ALTER TABLE IF EXISTS public.document_change_policies
    ADD CONSTRAINT document_change_policies_updated_by_fkey FOREIGN KEY (updated_by)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.document_change_policies
    ADD CONSTRAINT document_change_policies_workspace_id_fkey FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.document_template_versions
    ADD CONSTRAINT document_template_versions_created_by_fkey FOREIGN KEY (created_by)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.document_template_versions
    ADD CONSTRAINT document_template_versions_template_id_fkey FOREIGN KEY (template_id)
    REFERENCES public.doc_templates (id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.document_update_policies
    ADD CONSTRAINT document_update_policies_updated_by_fkey FOREIGN KEY (updated_by)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.document_versions
    ADD CONSTRAINT document_versions_doc_id_fkey FOREIGN KEY (doc_id)
    REFERENCES public.documents (doc_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.documents
    ADD CONSTRAINT documents_collection_id_fkey FOREIGN KEY (collection_id)
    REFERENCES public.doc_collections (id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.documents
    ADD CONSTRAINT documents_template_id_fkey FOREIGN KEY (template_id)
    REFERENCES public.doc_templates (id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_documents_template_id
    ON public.documents(template_id);

ALTER TABLE IF EXISTS public.external_integrations
    ADD CONSTRAINT external_integrations_updated_by_fkey FOREIGN KEY (updated_by)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.external_integrations
    ADD CONSTRAINT external_integrations_workspace_id_fkey FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.github_connections
    ADD CONSTRAINT fk_gh_conn_user FOREIGN KEY (user_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.github_connections
    ADD CONSTRAINT fk_gh_conn_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS idx_gh_conn_workspace
    ON public.github_connections(workspace_id);

ALTER TABLE IF EXISTS public.knowledge_chunks
    ADD CONSTRAINT knowledge_chunks_document_id_fkey FOREIGN KEY (document_id)
    REFERENCES public.documents (doc_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.knowledge_chunks
    ADD CONSTRAINT knowledge_chunks_repository_id_fkey FOREIGN KEY (repository_id)
    REFERENCES public.repositories (repository_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_repository
    ON public.knowledge_chunks(repository_id);

CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_embedding_hnsw
    ON public.knowledge_chunks USING hnsw (embedding vector_cosine_ops);

ALTER TABLE IF EXISTS public.manager_approval_delegations
    ADD CONSTRAINT manager_approval_delegations_delegate_id_fkey FOREIGN KEY (delegate_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.manager_approval_delegations
    ADD CONSTRAINT manager_approval_delegations_delegator_id_fkey FOREIGN KEY (delegator_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.manager_approval_delegations
    ADD CONSTRAINT manager_approval_delegations_workspace_id_fkey FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.manager_approval_policies
    ADD CONSTRAINT manager_approval_policies_updated_by_fkey FOREIGN KEY (updated_by)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.manager_approval_policies
    ADD CONSTRAINT manager_approval_policies_workspace_id_fkey FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.password_reset_tokens
    ADD CONSTRAINT password_reset_tokens_user_id_fkey FOREIGN KEY (user_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.pull_requests
    ADD CONSTRAINT fk_pr_repository FOREIGN KEY (repository_id)
    REFERENCES public.repositories (repository_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.repositories
    ADD CONSTRAINT fk_repo_connection FOREIGN KEY (connection_id)
    REFERENCES public.github_connections (connection_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE RESTRICT;

ALTER TABLE IF EXISTS public.repositories
    ADD CONSTRAINT fk_repo_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS idx_repo_workspace
    ON public.repositories(workspace_id);

ALTER TABLE IF EXISTS public.review_comments
    ADD CONSTRAINT review_comments_review_id_fkey FOREIGN KEY (review_id)
    REFERENCES public.reviews (review_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.reviews
    ADD CONSTRAINT reviews_doc_id_fkey FOREIGN KEY (doc_id)
    REFERENCES public.documents (doc_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.reviews
    ADD CONSTRAINT reviews_version_id_fkey FOREIGN KEY (version_id)
    REFERENCES public.document_versions (version_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.supported_languages
    ADD CONSTRAINT supported_languages_updated_by_fkey FOREIGN KEY (updated_by)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.user_notification_preferences
    ADD CONSTRAINT user_notification_preferences_user_id_fkey FOREIGN KEY (user_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS user_notification_preferences_pkey
    ON public.user_notification_preferences(user_id);

ALTER TABLE IF EXISTS public.workspace_members
    ADD CONSTRAINT fk_wm_role FOREIGN KEY (role_id)
    REFERENCES public.roles (role_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE RESTRICT;

ALTER TABLE IF EXISTS public.workspace_members
    ADD CONSTRAINT fk_wm_user FOREIGN KEY (user_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.workspace_members
    ADD CONSTRAINT fk_wm_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.workspaces
    ADD CONSTRAINT fk_workspaces_owner FOREIGN KEY (owner_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE RESTRICT;

-- Multi-tenant & Approval Gate Foreign Keys & Indexes
ALTER TABLE IF EXISTS public.users
    ADD CONSTRAINT fk_users_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.users
    ADD CONSTRAINT fk_users_role FOREIGN KEY (role_id)
    REFERENCES public.roles (role_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.users
    ADD CONSTRAINT fk_users_approved_by FOREIGN KEY (approved_by)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.doc_collections
    ADD CONSTRAINT fk_doc_collections_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.ci_tokens
    ADD CONSTRAINT fk_ci_tokens_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.document_update_policies
    ADD CONSTRAINT fk_doc_update_policies_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.audit_logs
    ADD CONSTRAINT fk_audit_logs_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.jobs
    ADD CONSTRAINT fk_jobs_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.webhook_deliveries
    ADD CONSTRAINT fk_webhook_deliveries_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE SET NULL;

ALTER TABLE IF EXISTS public.doc_templates
    ADD CONSTRAINT fk_doc_templates_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION
    ON DELETE CASCADE;

CREATE UNIQUE INDEX IF NOT EXISTS uk_doc_templates_global_type
    ON public.doc_templates(type) WHERE workspace_id IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_doc_templates_ws_type
    ON public.doc_templates(workspace_id, type) WHERE workspace_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_users_workspace_id ON public.users(workspace_id);
CREATE INDEX IF NOT EXISTS idx_users_status ON public.users(status);
CREATE INDEX IF NOT EXISTS idx_users_role_id ON public.users(role_id);
CREATE INDEX IF NOT EXISTS idx_users_github_user_id ON public.users(github_user_id);
CREATE INDEX IF NOT EXISTS idx_workspace_members_user_id ON public.workspace_members(user_id);
CREATE INDEX IF NOT EXISTS idx_doc_collections_workspace_id ON public.doc_collections(workspace_id);
CREATE INDEX IF NOT EXISTS idx_ci_tokens_workspace_id ON public.ci_tokens(workspace_id);
CREATE INDEX IF NOT EXISTS idx_ci_tokens_repo_id ON public.ci_tokens(repository_id);
CREATE INDEX IF NOT EXISTS idx_audit_logs_workspace_created ON public.audit_logs(workspace_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_jobs_workspace_status ON public.jobs(workspace_id, status);
CREATE INDEX IF NOT EXISTS idx_documents_repo_id ON public.documents(repo_id);
CREATE INDEX IF NOT EXISTS idx_documents_collection_id ON public.documents(collection_id);
CREATE INDEX IF NOT EXISTS idx_document_versions_doc_id ON public.document_versions(doc_id);
CREATE INDEX IF NOT EXISTS idx_reviews_doc_id ON public.reviews(doc_id);
CREATE INDEX IF NOT EXISTS idx_code_entities_repository_id ON public.code_entities(repository_id);
CREATE INDEX IF NOT EXISTS idx_pull_requests_repository_id ON public.pull_requests(repository_id);
CREATE INDEX IF NOT EXISTS idx_commits_repository_id ON public.commits(repository_id);
CREATE INDEX IF NOT EXISTS idx_doc_change_alerts_repo_status ON public.document_change_alerts(repository_id, status);
CREATE INDEX IF NOT EXISTS idx_drift_alerts_repo_id ON public.drift_alerts(repo_id);
CREATE INDEX IF NOT EXISTS idx_doc_change_policies_workspace_id ON public.document_change_policies(workspace_id);
CREATE INDEX IF NOT EXISTS idx_manager_delegations_workspace_id ON public.manager_approval_delegations(workspace_id);

-- 8. Default Seed Data: Roles & Default Workspace
INSERT INTO public.roles (role_id, role_name, description)
VALUES
    (1, 'ADMIN', 'Quản trị viên toàn hệ thống'),
    (2, 'TECH_LEAD', 'Trưởng nhóm kỹ thuật'),
    (3, 'MANAGER', 'Quản lý phê duyệt xuất bản (Cấp 2)'),
    (4, 'STAFF', 'Nhân viên thẩm định tài liệu (Cấp 1)'),
    (5, 'DEVELOPER', 'Lập trình viên biên soạn tài liệu')
ON CONFLICT (role_name) DO UPDATE SET
    description = EXCLUDED.description;

INSERT INTO public.users (user_id, email, password_hash, full_name, status)
VALUES (1, 'system@livingdocs.internal', '$2a$10$7EqJtq98hPqEX7fNZaFWoOHi7BfG9O6d/2.N9x7BfG9O6d/2.N9x7', 'LivingDocs System Admin', 'ACTIVE')
ON CONFLICT (user_id) DO NOTHING;

INSERT INTO public.workspaces (workspace_id, name, slug, owner_id)
VALUES (1, 'LivingDocs Core Workspace', 'livingdocs-core', 1)
ON CONFLICT (workspace_id) DO NOTHING;

-- Sync sequences after explicit seed IDs
SELECT setval(pg_get_serial_sequence('public.roles', 'role_id'), COALESCE((SELECT MAX(role_id) FROM public.roles), 1), true);
SELECT setval(pg_get_serial_sequence('public.users', 'user_id'), COALESCE((SELECT MAX(user_id) FROM public.users), 1), true);
SELECT setval(pg_get_serial_sequence('public.workspaces', 'workspace_id'), COALESCE((SELECT MAX(workspace_id) FROM public.workspaces), 1), true);

-- 9. ZAZA AI Chat Conversations, Messages, Async Queue & In-App Notifications
CREATE TABLE IF NOT EXISTS public.chat_conversations
(
    conversation_id bigserial NOT NULL,
    user_id bigint NOT NULL,
    workspace_id bigint,
    repository_id bigint,
    title character varying(255) COLLATE pg_catalog."default",
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chat_conversations_pkey PRIMARY KEY (conversation_id)
);

CREATE TABLE IF NOT EXISTS public.chat_messages
(
    message_id bigserial NOT NULL,
    conversation_id bigint NOT NULL,
    user_id bigint NOT NULL,
    role character varying(20) COLLATE pg_catalog."default" NOT NULL,
    content text COLLATE pg_catalog."default" NOT NULL,
    query_mode character varying(30) COLLATE pg_catalog."default",
    generated_sql text COLLATE pg_catalog."default",
    provider character varying(50) COLLATE pg_catalog."default",
    model character varying(100) COLLATE pg_catalog."default",
    status character varying(30) COLLATE pg_catalog."default" NOT NULL DEFAULT 'COMPLETED'::character varying,
    error_message text COLLATE pg_catalog."default",
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chat_messages_pkey PRIMARY KEY (message_id)
);

CREATE TABLE IF NOT EXISTS public.chat_message_queue
(
    queue_id bigserial NOT NULL,
    conversation_id bigint NOT NULL,
    user_message_id bigint NOT NULL,
    user_id bigint NOT NULL,
    workspace_id bigint,
    repository_id bigint,
    doc_id bigint,
    payload_json text COLLATE pg_catalog."default" NOT NULL DEFAULT '{}'::text,
    status character varying(30) COLLATE pg_catalog."default" NOT NULL DEFAULT 'QUEUED'::character varying,
    attempts integer NOT NULL DEFAULT 0,
    max_attempts integer NOT NULL DEFAULT 3,
    last_error text COLLATE pg_catalog."default",
    locked_at timestamp with time zone,
    next_retry_at timestamp with time zone,
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chat_message_queue_pkey PRIMARY KEY (queue_id)
);

CREATE TABLE IF NOT EXISTS public.notifications
(
    notification_id bigserial NOT NULL,
    user_id bigint NOT NULL,
    workspace_id bigint,
    type character varying(50) COLLATE pg_catalog."default" NOT NULL,
    title character varying(255) COLLATE pg_catalog."default" NOT NULL,
    message text COLLATE pg_catalog."default" NOT NULL,
    reference_type character varying(50) COLLATE pg_catalog."default",
    reference_id bigint,
    is_read boolean NOT NULL DEFAULT false,
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT notifications_pkey PRIMARY KEY (notification_id)
);

ALTER TABLE IF EXISTS public.chat_conversations
    ADD CONSTRAINT fk_chat_conversations_user FOREIGN KEY (user_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_conversations
    ADD CONSTRAINT fk_chat_conversations_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_conversations
    ADD CONSTRAINT fk_chat_conversations_repository FOREIGN KEY (repository_id)
    REFERENCES public.repositories (repository_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_messages
    ADD CONSTRAINT fk_chat_messages_conversation FOREIGN KEY (conversation_id)
    REFERENCES public.chat_conversations (conversation_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_messages
    ADD CONSTRAINT fk_chat_messages_user FOREIGN KEY (user_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_message_queue
    ADD CONSTRAINT fk_chat_queue_conversation FOREIGN KEY (conversation_id)
    REFERENCES public.chat_conversations (conversation_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_message_queue
    ADD CONSTRAINT fk_chat_queue_user_message FOREIGN KEY (user_message_id)
    REFERENCES public.chat_messages (message_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_message_queue
    ADD CONSTRAINT fk_chat_queue_user FOREIGN KEY (user_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_message_queue
    ADD CONSTRAINT fk_chat_queue_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_message_queue
    ADD CONSTRAINT fk_chat_queue_repository FOREIGN KEY (repository_id)
    REFERENCES public.repositories (repository_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.chat_message_queue
    ADD CONSTRAINT fk_chat_queue_doc FOREIGN KEY (doc_id)
    REFERENCES public.documents (doc_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.notifications
    ADD CONSTRAINT fk_notifications_user FOREIGN KEY (user_id)
    REFERENCES public.users (user_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

ALTER TABLE IF EXISTS public.notifications
    ADD CONSTRAINT fk_notifications_workspace FOREIGN KEY (workspace_id)
    REFERENCES public.workspaces (workspace_id) MATCH SIMPLE
    ON UPDATE NO ACTION ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS idx_chat_conversations_user_repo_updated
    ON public.chat_conversations(user_id, repository_id, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_chat_conversations_workspace
    ON public.chat_conversations(workspace_id);

CREATE INDEX IF NOT EXISTS idx_chat_messages_conv_created
    ON public.chat_messages(conversation_id, created_at ASC, message_id ASC);
CREATE INDEX IF NOT EXISTS idx_chat_messages_user_created
    ON public.chat_messages(user_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_chat_queue_poll
    ON public.chat_message_queue(status, next_retry_at, created_at ASC, queue_id ASC);
CREATE INDEX IF NOT EXISTS idx_chat_queue_conv_status
    ON public.chat_message_queue(conversation_id, status);
CREATE INDEX IF NOT EXISTS idx_chat_queue_user_status
    ON public.chat_message_queue(user_id, status);

CREATE INDEX IF NOT EXISTS idx_notifications_user_read_created
    ON public.notifications(user_id, is_read, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_notifications_workspace_created
    ON public.notifications(workspace_id, created_at DESC);

-- Enable Row-Level Security on all public tables (blocks public Supabase PostgREST access)
DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN
        SELECT tablename
        FROM pg_tables
        WHERE schemaname = 'public' AND rowsecurity = false
    LOOP
        EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY;', r.tablename);
    END LOOP;
END $$;

COMMIT;

