package com.example.livingdocs_backend.infrastructure.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class DatabaseSchemaBootstrap implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("ALTER TABLE documents ADD COLUMN IF NOT EXISTS template_id BIGINT");
            jdbcTemplate.execute("ALTER TABLE documents ADD COLUMN IF NOT EXISTS source_type VARCHAR(50) DEFAULT 'MANUAL'");
            jdbcTemplate.execute("ALTER TABLE documents ADD COLUMN IF NOT EXISTS source_url VARCHAR(1024)");
            jdbcTemplate.execute("ALTER TABLE doc_collections ADD COLUMN IF NOT EXISTS module_tag VARCHAR(150)");
            jdbcTemplate.execute("ALTER TABLE doc_collections ADD COLUMN IF NOT EXISTS owner_id BIGINT");
            jdbcTemplate.execute("ALTER TABLE doc_collections ADD COLUMN IF NOT EXISTS owner_name VARCHAR(150)");
            jdbcTemplate.execute("ALTER TABLE doc_collections ADD COLUMN IF NOT EXISTS owner_email VARCHAR(255)");
            jdbcTemplate.execute("ALTER TABLE doc_collections ADD COLUMN IF NOT EXISTS owner_role VARCHAR(50)");
            jdbcTemplate.execute("ALTER TABLE document_versions ADD COLUMN IF NOT EXISTS commit_hash VARCHAR(256)");
            jdbcTemplate.execute("ALTER TABLE document_versions ADD COLUMN IF NOT EXISTS commit_url VARCHAR(1024)");
            jdbcTemplate.execute("ALTER TABLE document_versions ADD COLUMN IF NOT EXISTS published_at TIMESTAMP");

            jdbcTemplate.execute("ALTER TABLE jobs ADD COLUMN IF NOT EXISTS result_json TEXT");
            jdbcTemplate.execute("ALTER TABLE jobs ADD COLUMN IF NOT EXISTS payload_json TEXT NOT NULL DEFAULT '{}'");
            jdbcTemplate.execute("ALTER TABLE jobs ADD COLUMN IF NOT EXISTS last_error TEXT");
            jdbcTemplate.execute("ALTER TABLE jobs ADD COLUMN IF NOT EXISTS locked_at TIMESTAMP WITH TIME ZONE");
            jdbcTemplate.execute("ALTER TABLE jobs ADD COLUMN IF NOT EXISTS next_retry_at TIMESTAMP WITH TIME ZONE");

            jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS user_notification_preferences (
                    user_id BIGINT PRIMARY KEY,
                    email_enabled BOOLEAN NOT NULL DEFAULT true,
                    github_enabled BOOLEAN NOT NULL DEFAULT true,
                    review_enabled BOOLEAN NOT NULL DEFAULT true,
                    document_enabled BOOLEAN NOT NULL DEFAULT true,
                    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
            """);

            // R4: Review comments persistence enhancements
            try {
                jdbcTemplate.execute("ALTER TABLE review_comments ADD COLUMN IF NOT EXISTS doc_id BIGINT");
                jdbcTemplate.execute("ALTER TABLE review_comments ADD COLUMN IF NOT EXISTS status VARCHAR(20) DEFAULT 'OPEN'");
                jdbcTemplate.execute("ALTER TABLE review_comments ADD COLUMN IF NOT EXISTS author_email VARCHAR(100)");
                jdbcTemplate.execute("ALTER TABLE review_comments ADD COLUMN IF NOT EXISTS author_role VARCHAR(50)");
                jdbcTemplate.execute("ALTER TABLE review_comments ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP");
                try {
                    jdbcTemplate.execute("ALTER TABLE review_comments ALTER COLUMN review_id DROP NOT NULL");
                } catch (Exception ignore) {}
                try {
                    jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_review_comments_doc_id ON review_comments(doc_id)");
                    jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_review_comments_status ON review_comments(status)");
                } catch (Exception ignore) {}
            } catch (Exception e) {
                log.debug("[DatabaseSchemaBootstrap] review_comments DDL update skipped/failed: {}", e.getMessage());
            }

            // R6: Relational manager approval policies & delegations
            try {
                jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS manager_approval_policies (
                        policy_id BIGSERIAL PRIMARY KEY,
                        workspace_id BIGINT NOT NULL DEFAULT 1,
                        document_type VARCHAR(100) NOT NULL,
                        approval_required BOOLEAN NOT NULL DEFAULT true,
                        merge_policy VARCHAR(20) NOT NULL DEFAULT 'WARN',
                        tiers INTEGER NOT NULL DEFAULT 2,
                        description TEXT,
                        updated_by BIGINT,
                        updated_by_email VARCHAR(255),
                        created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        CONSTRAINT uk_manager_policy_workspace_type UNIQUE (workspace_id, document_type)
                    )
                """);
                jdbcTemplate.execute("ALTER TABLE manager_approval_policies ADD COLUMN IF NOT EXISTS tiers INTEGER DEFAULT 2");
                jdbcTemplate.execute("ALTER TABLE manager_approval_policies ADD COLUMN IF NOT EXISTS description TEXT");
                jdbcTemplate.execute("ALTER TABLE manager_approval_policies ADD COLUMN IF NOT EXISTS updated_by_email VARCHAR(255)");

                jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS manager_approval_delegations (
                        delegation_id BIGSERIAL PRIMARY KEY,
                        workspace_id BIGINT NOT NULL DEFAULT 1,
                        delegator_id BIGINT NOT NULL,
                        delegate_id BIGINT NOT NULL,
                        delegator_name VARCHAR(150),
                        delegator_email VARCHAR(255),
                        delegatee_name VARCHAR(150),
                        delegatee_email VARCHAR(255),
                        active BOOLEAN NOT NULL DEFAULT true,
                        starts_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        ends_at TIMESTAMP WITH TIME ZONE,
                        reason TEXT,
                        created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
                    )
                """);
                jdbcTemplate.execute("ALTER TABLE manager_approval_delegations ADD COLUMN IF NOT EXISTS delegator_name VARCHAR(150)");
                jdbcTemplate.execute("ALTER TABLE manager_approval_delegations ADD COLUMN IF NOT EXISTS delegatee_name VARCHAR(150)");
                jdbcTemplate.execute("ALTER TABLE manager_approval_delegations ADD COLUMN IF NOT EXISTS delegator_email VARCHAR(255)");
                jdbcTemplate.execute("ALTER TABLE manager_approval_delegations ADD COLUMN IF NOT EXISTS delegatee_email VARCHAR(255)");
                jdbcTemplate.execute("ALTER TABLE manager_approval_delegations ADD COLUMN IF NOT EXISTS active BOOLEAN DEFAULT true");
                try {
                    jdbcTemplate.execute("ALTER TABLE manager_approval_delegations ALTER COLUMN delegator_id DROP NOT NULL");
                    jdbcTemplate.execute("ALTER TABLE manager_approval_delegations ALTER COLUMN delegate_id DROP NOT NULL");
                } catch (Exception ignore) {}
            } catch (Exception e) {
                log.debug("[DatabaseSchemaBootstrap] manager_approval DDL update skipped/failed: {}", e.getMessage());
            }

            // Tự động seed 5 vai trò chuẩn (ADMIN, TECH_LEAD, MANAGER, STAFF, DEVELOPER) và default workspace (workspace_id = 1)
            // để không bao giờ lỗi khi đổi role sang STAFF hoặc gán thành viên trên DB mới
            try {
                jdbcTemplate.execute("""
                    INSERT INTO roles (role_id, role_name, description)
                    VALUES
                        (1, 'ADMIN', 'Quản trị viên toàn hệ thống'),
                        (2, 'TECH_LEAD', 'Trưởng nhóm kỹ thuật'),
                        (3, 'MANAGER', 'Quản lý phê duyệt xuất bản (Cấp 2)'),
                        (4, 'STAFF', 'Nhân viên thẩm định tài liệu (Cấp 1)'),
                        (5, 'DEVELOPER', 'Lập trình viên biên soạn tài liệu')
                    ON CONFLICT (role_name) DO UPDATE SET
                        description = EXCLUDED.description
                """);

                // Đảm bảo có ít nhất 1 user để làm owner cho workspace mặc định nếu bảng users hoàn toàn trống
                jdbcTemplate.execute("""
                    INSERT INTO users (user_id, email, password_hash, full_name, status)
                    SELECT 1, 'system@livingdocs.internal', '$2a$10$7EqJtq98hPqEX7fNZaFWoOHi7BfG9O6d/2.N9x7BfG9O6d/2.N9x7', 'LivingDocs System Admin', 'ACTIVE'
                    WHERE NOT EXISTS (SELECT 1 FROM users)
                    ON CONFLICT DO NOTHING
                """);

                jdbcTemplate.execute("""
                    INSERT INTO workspaces (workspace_id, name, slug, owner_id)
                    SELECT 1, 'LivingDocs Core Workspace', 'livingdocs-core',
                           COALESCE((SELECT MIN(user_id) FROM users), 1)
                    WHERE NOT EXISTS (SELECT 1 FROM workspaces WHERE workspace_id = 1)
                    ON CONFLICT (workspace_id) DO NOTHING
                """);
                log.info("[DatabaseSchemaBootstrap] Đã kiểm tra và tự động seed roles (DEVELOPER, STAFF, MANAGER, TECH_LEAD, ADMIN) và default workspace thành công.");
            } catch (Exception seedEx) {
                log.debug("[DatabaseSchemaBootstrap] Bỏ qua seed roles/workspaces: {}", seedEx.getMessage());
            }

            jdbcTemplate.execute("""
                INSERT INTO doc_templates (id, name, type, structure_json, is_default)
                VALUES
                  (1, 'API Reference', 'API_REFERENCE', '{}'::jsonb, false),
                  (2, 'Project README', 'PROJECT_README', '{}'::jsonb, false),
                  (3, 'Module Guide', 'MODULE_GUIDE', '{}'::jsonb, false),
                  (4, 'Architecture ADR', 'ARCHITECTURE_ADR', '{}'::jsonb, false),
                  (6, 'Tài liệu Dự án Tiêu chuẩn (10 Phần)', 'PROJECT_DOCUMENTATION', '{"sections": [
                    {"key": "cover_history_toc", "title": "Phần đầu tài liệu", "hint": "Trang bìa, Lịch sử chỉnh sửa tài liệu và Mục lục.", "required": true},
                    {"key": "introduction", "title": "Giới thiệu", "hint": "Mục đích, đối tượng sử dụng, phạm vi, thuật ngữ viết tắt và tài liệu tham khảo.", "required": true},
                    {"key": "system_requirements", "title": "Yêu cầu hệ thống", "hint": "Phần cứng (CPU, RAM, ổ đĩa), hệ điều hành/trình duyệt và kết nối mạng.", "required": true},
                    {"key": "installation_config", "title": "Cài đặt và cấu hình", "hint": "Tải về và cài đặt từng bước, cấu hình ban đầu, cập nhật/gỡ cài đặt.", "required": true},
                    {"key": "getting_started", "title": "Bắt đầu sử dụng", "hint": "Đăng nhập/đăng xuất, giao diện chính, phân quyền và quick start.", "required": true},
                    {"key": "features_guide", "title": "Hướng dẫn chi tiết từng chức năng", "hint": "Mục đích, điều kiện cần, các bước thực hiện, kết quả mong đợi từng chức năng.", "required": true},
                    {"key": "troubleshooting", "title": "Xử lý sự cố", "hint": "Bảng mã lỗi và thông báo lỗi, nguyên nhân, cách khắc phục, FAQ.", "required": true},
                    {"key": "security_backup", "title": "Bảo mật và sao lưu", "hint": "Bảo mật tài khoản, dữ liệu, sao lưu và phục hồi dữ liệu.", "required": true},
                    {"key": "support", "title": "Hỗ trợ", "hint": "Thông tin liên hệ hỗ trợ, cách báo lỗi và gửi phản hồi.", "required": true},
                    {"key": "appendix", "title": "Phụ lục", "hint": "Danh sách phím tắt, bảng thuật ngữ, giấy phép bản quyền, mẫu biểu.", "required": false}
                  ]}'::jsonb, true)
                ON CONFLICT (id) DO UPDATE SET
                  name = EXCLUDED.name,
                  structure_json = EXCLUDED.structure_json,
                  is_default = EXCLUDED.is_default
            """);
            log.info("[DatabaseSchemaBootstrap] Đã kiểm tra và đồng bộ doc_templates, document_versions, jobs thành công.");

            // ponytail: Dọn dẹp mock drift alerts và mock code_entities giả lập nếu có, tuyệt đối không tự động seed dữ liệu giả
            try {
                jdbcTemplate.execute("DELETE FROM document_change_alerts WHERE source_commit = '7f8a9bc' AND source_pr_id = 12");
                jdbcTemplate.execute("DELETE FROM code_entities WHERE repository_id = 7 AND commit_hash IN ('abce396', 'a9838a1', 'dd75419')");
                log.info("[DatabaseSchemaBootstrap] Đã kiểm tra và dọn dẹp mock drift alerts & mock code_entities nếu tồn tại.");
            } catch (Exception ex) {
                log.debug("[DatabaseSchemaBootstrap] Bỏ qua dọn dẹp mock data: {}", ex.getMessage());
            }

            // Khởi tạo bảng code_entities nếu chưa có
            jdbcTemplate.execute("""
                        CREATE TABLE IF NOT EXISTS code_entities (
                            entity_id BIGSERIAL PRIMARY KEY,
                            repository_id BIGINT NOT NULL,
                            file_path VARCHAR(500) NOT NULL,
                            entity_type VARCHAR(50) NOT NULL,
                            class_name VARCHAR(255),
                            method_name VARCHAR(255),
                            signature TEXT,
                            return_type VARCHAR(150),
                            parameters TEXT,
                            start_line INTEGER,
                            end_line INTEGER,
                            commit_hash VARCHAR(64) NOT NULL,
                            doc_status VARCHAR(50) NOT NULL DEFAULT 'UNDOCUMENTED',
                            imports TEXT,
                            extends_class VARCHAR(255),
                            implements_interfaces TEXT,
                            call_targets TEXT,
                            created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
                            updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
                        )
                    """);

            try {
                jdbcTemplate.execute("ALTER TABLE code_entities ADD COLUMN IF NOT EXISTS imports TEXT");
                jdbcTemplate.execute("ALTER TABLE code_entities ADD COLUMN IF NOT EXISTS extends_class VARCHAR(255)");
                jdbcTemplate.execute("ALTER TABLE code_entities ADD COLUMN IF NOT EXISTS implements_interfaces TEXT");
                jdbcTemplate.execute("ALTER TABLE code_entities ADD COLUMN IF NOT EXISTS call_targets TEXT");
            } catch (Exception ex) {
                log.debug("[DatabaseSchemaBootstrap] code_entities columns update skipped/failed: {}", ex.getMessage());
            }

            // ponytail: Khởi tạo extension vector, bảng knowledge_chunks và HNSW index an toàn
            try {
                jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
                jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS knowledge_chunks (
                        chunk_id BIGSERIAL PRIMARY KEY,
                        repository_id BIGINT,
                        document_id BIGINT,
                        source_path VARCHAR(500) NOT NULL,
                        content TEXT NOT NULL,
                        commit_hash VARCHAR(64),
                        embedding vector(768),
                        created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
                    )
                """);
                jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_embedding_hnsw
                    ON knowledge_chunks USING hnsw (embedding vector_cosine_ops)
                """);
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_repository ON knowledge_chunks(repository_id)");
                jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_knowledge_chunks_document ON knowledge_chunks(document_id)");
                log.info("[DatabaseSchemaBootstrap] Đã kiểm tra và đồng bộ bảng knowledge_chunks và HNSW index.");
            } catch (Exception ex) {
                log.debug("[DatabaseSchemaBootstrap] Bỏ qua khởi tạo pgvector / knowledge_chunks (có thể database không hỗ trợ pgvector): {}", ex.getMessage());
            }

            log.info(
                    "[DatabaseSchemaBootstrap] Đã kiểm tra và đồng bộ doc_templates, document_versions, jobs, code_entities, knowledge_chunks thành công.");
        } catch (Exception ex) {
            log.debug(
                    "[DatabaseSchemaBootstrap] Bỏ qua đồng bộ schema tự động (có thể đang chạy môi trường H2/Test): {}",
                    ex.getMessage());
        }

        // Multi-tenant & Approval Gate DDL, constraints, indexes, sequence syncs & idempotent backfills
        // Kept in its own top-level try/catch so any earlier legacy statement error never skips tenant migration.
        try {
            bootstrapMultiTenantAndApprovalSchema();
            log.info("[DatabaseSchemaBootstrap] Đã đồng bộ schema multi-tenant & approval gate thành công.");
        } catch (Exception ex) {
            log.debug("[DatabaseSchemaBootstrap] Bỏ qua đồng bộ schema multi-tenant: {}", ex.getMessage());
        }

        try {
            bootstrapChatQueueAndNotificationSchema();
            log.info("[DatabaseSchemaBootstrap] Đã đồng bộ schema ZAZA AI chat queue & notifications thành công.");
        } catch (Exception ex) {
            log.debug("[DatabaseSchemaBootstrap] Bỏ qua đồng bộ schema chat queue & notifications: {}", ex.getMessage());
        }
    }

    private void bootstrapChatQueueAndNotificationSchema() {
        execQuietly("""
            CREATE TABLE IF NOT EXISTS chat_conversations (
                conversation_id BIGSERIAL PRIMARY KEY,
                user_id BIGINT NOT NULL,
                workspace_id BIGINT,
                repository_id BIGINT,
                title VARCHAR(255),
                created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
        """);

        execQuietly("""
            CREATE TABLE IF NOT EXISTS chat_messages (
                message_id BIGSERIAL PRIMARY KEY,
                conversation_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                role VARCHAR(20) NOT NULL,
                content TEXT NOT NULL,
                query_mode VARCHAR(30),
                generated_sql TEXT,
                provider VARCHAR(50),
                model VARCHAR(100),
                status VARCHAR(30) NOT NULL DEFAULT 'COMPLETED',
                error_message TEXT,
                created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
        """);

        execQuietly("""
            CREATE TABLE IF NOT EXISTS chat_message_queue (
                queue_id BIGSERIAL PRIMARY KEY,
                conversation_id BIGINT NOT NULL,
                user_message_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                workspace_id BIGINT,
                repository_id BIGINT,
                doc_id BIGINT,
                payload_json TEXT NOT NULL DEFAULT '{}',
                status VARCHAR(30) NOT NULL DEFAULT 'QUEUED',
                attempts INTEGER NOT NULL DEFAULT 0,
                max_attempts INTEGER NOT NULL DEFAULT 3,
                last_error TEXT,
                locked_at TIMESTAMP WITH TIME ZONE,
                next_retry_at TIMESTAMP WITH TIME ZONE,
                created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
        """);

        execQuietly("""
            CREATE TABLE IF NOT EXISTS notifications (
                notification_id BIGSERIAL PRIMARY KEY,
                user_id BIGINT NOT NULL,
                workspace_id BIGINT,
                type VARCHAR(50) NOT NULL,
                title VARCHAR(255) NOT NULL,
                message TEXT NOT NULL,
                reference_type VARCHAR(50),
                reference_id BIGINT,
                is_read BOOLEAN NOT NULL DEFAULT false,
                created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
        """);

        execQuietly("""
            DO $$ BEGIN
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_conversations_user') THEN
                    ALTER TABLE chat_conversations ADD CONSTRAINT fk_chat_conversations_user
                        FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_conversations_workspace') THEN
                    ALTER TABLE chat_conversations ADD CONSTRAINT fk_chat_conversations_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_conversations_repository') THEN
                    ALTER TABLE chat_conversations ADD CONSTRAINT fk_chat_conversations_repository
                        FOREIGN KEY (repository_id) REFERENCES repositories(repository_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_messages_conversation') THEN
                    ALTER TABLE chat_messages ADD CONSTRAINT fk_chat_messages_conversation
                        FOREIGN KEY (conversation_id) REFERENCES chat_conversations(conversation_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_messages_user') THEN
                    ALTER TABLE chat_messages ADD CONSTRAINT fk_chat_messages_user
                        FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_queue_conversation') THEN
                    ALTER TABLE chat_message_queue ADD CONSTRAINT fk_chat_queue_conversation
                        FOREIGN KEY (conversation_id) REFERENCES chat_conversations(conversation_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_queue_user_message') THEN
                    ALTER TABLE chat_message_queue ADD CONSTRAINT fk_chat_queue_user_message
                        FOREIGN KEY (user_message_id) REFERENCES chat_messages(message_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_queue_user') THEN
                    ALTER TABLE chat_message_queue ADD CONSTRAINT fk_chat_queue_user
                        FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_queue_workspace') THEN
                    ALTER TABLE chat_message_queue ADD CONSTRAINT fk_chat_queue_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_queue_repository') THEN
                    ALTER TABLE chat_message_queue ADD CONSTRAINT fk_chat_queue_repository
                        FOREIGN KEY (repository_id) REFERENCES repositories(repository_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_chat_queue_doc') THEN
                    ALTER TABLE chat_message_queue ADD CONSTRAINT fk_chat_queue_doc
                        FOREIGN KEY (doc_id) REFERENCES documents(doc_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_notifications_user') THEN
                    ALTER TABLE notifications ADD CONSTRAINT fk_notifications_user
                        FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_notifications_workspace') THEN
                    ALTER TABLE notifications ADD CONSTRAINT fk_notifications_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE CASCADE;
                END IF;
            END $$;
        """);

        execQuietly("CREATE INDEX IF NOT EXISTS idx_chat_conversations_user_repo_updated ON chat_conversations(user_id, repository_id, updated_at DESC)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_chat_conversations_workspace ON chat_conversations(workspace_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_chat_messages_conv_created ON chat_messages(conversation_id, created_at ASC, message_id ASC)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_chat_messages_user_created ON chat_messages(user_id, created_at DESC)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_chat_queue_poll ON chat_message_queue(status, next_retry_at, created_at ASC, queue_id ASC)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_chat_queue_conv_status ON chat_message_queue(conversation_id, status)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_chat_queue_user_status ON chat_message_queue(user_id, status)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_notifications_user_read_created ON notifications(user_id, is_read, created_at DESC)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_notifications_workspace_created ON notifications(workspace_id, created_at DESC)");
    }

    private void bootstrapMultiTenantAndApprovalSchema() {
        execQuietly("ALTER TABLE documents ADD COLUMN IF NOT EXISTS is_frozen BOOLEAN NOT NULL DEFAULT FALSE");
        execQuietly("ALTER TABLE repositories ALTER COLUMN connection_id DROP NOT NULL");

        // 1. Columns on users (approval gate + 0..1 enterprise/workspace + authoritative role_id + GitHub identity)
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS workspace_id BIGINT");
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS role_id BIGINT");
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS github_user_id BIGINT");
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS github_username VARCHAR(100)");
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS rejection_reason TEXT");
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS approved_by BIGINT");
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS approved_at TIMESTAMP WITH TIME ZONE");
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS ai_blocked BOOLEAN NOT NULL DEFAULT FALSE");
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS ai_warning_message TEXT");
        execQuietly("ALTER TABLE users ADD COLUMN IF NOT EXISTS ai_warned_at TIMESTAMP WITH TIME ZONE");
        execQuietly("ALTER TABLE chat_conversations ADD COLUMN IF NOT EXISTS client_ip VARCHAR(100)");
        execQuietly("ALTER TABLE chat_conversations ADD COLUMN IF NOT EXISTS source VARCHAR(40) NOT NULL DEFAULT 'ZAZA_CHAT'");
        execQuietly("ALTER TABLE chat_conversations ADD COLUMN IF NOT EXISTS user_deleted BOOLEAN NOT NULL DEFAULT FALSE");
        execQuietly("ALTER TABLE chat_conversations ALTER COLUMN user_id DROP NOT NULL");
        execQuietly("ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS client_ip VARCHAR(100)");
        execQuietly("ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS token_count INTEGER NOT NULL DEFAULT 0");
        execQuietly("ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS is_violation BOOLEAN NOT NULL DEFAULT FALSE");
        execQuietly("ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS violation_reason VARCHAR(255)");
        execQuietly("ALTER TABLE chat_messages ALTER COLUMN user_id DROP NOT NULL");

        execQuietly("""
            CREATE TABLE IF NOT EXISTS diagram_image_cache (
                image_sha256 VARCHAR(64) PRIMARY KEY,
                source_url VARCHAR(1024),
                mime_type VARCHAR(60),
                summary_text TEXT NOT NULL,
                updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
        """);

        execQuietly("""
            CREATE TABLE IF NOT EXISTS external_doc_sync_cache (
                cache_id BIGSERIAL PRIMARY KEY,
                document_id BIGINT NOT NULL UNIQUE,
                commit_sha VARCHAR(64),
                content_hash VARCHAR(64) NOT NULL,
                image_hashes_json TEXT,
                suggestions_json TEXT NOT NULL,
                updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
        """);

        // 2. Tenant workspace_id columns on domain tables
        execQuietly("ALTER TABLE doc_collections ADD COLUMN IF NOT EXISTS workspace_id BIGINT NOT NULL DEFAULT 1");
        execQuietly("ALTER TABLE ci_tokens ADD COLUMN IF NOT EXISTS workspace_id BIGINT NOT NULL DEFAULT 1");
        execQuietly("ALTER TABLE document_update_policies ADD COLUMN IF NOT EXISTS workspace_id BIGINT NOT NULL DEFAULT 1");
        execQuietly("ALTER TABLE audit_logs ADD COLUMN IF NOT EXISTS workspace_id BIGINT");
        execQuietly("ALTER TABLE jobs ADD COLUMN IF NOT EXISTS workspace_id BIGINT");
        execQuietly("ALTER TABLE webhook_deliveries ADD COLUMN IF NOT EXISTS workspace_id BIGINT");
        execQuietly("ALTER TABLE doc_templates ADD COLUMN IF NOT EXISTS workspace_id BIGINT");

        // 3. Postgres-safe idempotent FK & unique constraints via pg_constraint check
        execQuietly("""
            DO $$ BEGIN
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_users_workspace') THEN
                    ALTER TABLE users ADD CONSTRAINT fk_users_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE SET NULL;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_users_role') THEN
                    ALTER TABLE users ADD CONSTRAINT fk_users_role
                        FOREIGN KEY (role_id) REFERENCES roles(role_id) ON DELETE SET NULL;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_users_approved_by') THEN
                    ALTER TABLE users ADD CONSTRAINT fk_users_approved_by
                        FOREIGN KEY (approved_by) REFERENCES users(user_id) ON DELETE SET NULL;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_doc_collections_workspace') THEN
                    ALTER TABLE doc_collections ADD CONSTRAINT fk_doc_collections_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_ci_tokens_workspace') THEN
                    ALTER TABLE ci_tokens ADD CONSTRAINT fk_ci_tokens_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_doc_update_policies_workspace') THEN
                    ALTER TABLE document_update_policies ADD CONSTRAINT fk_doc_update_policies_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE CASCADE;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_audit_logs_workspace') THEN
                    ALTER TABLE audit_logs ADD CONSTRAINT fk_audit_logs_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE SET NULL;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_jobs_workspace') THEN
                    ALTER TABLE jobs ADD CONSTRAINT fk_jobs_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE SET NULL;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_webhook_deliveries_workspace') THEN
                    ALTER TABLE webhook_deliveries ADD CONSTRAINT fk_webhook_deliveries_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE SET NULL;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_doc_templates_workspace') THEN
                    ALTER TABLE doc_templates ADD CONSTRAINT fk_doc_templates_workspace
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(workspace_id) ON DELETE CASCADE;
                END IF;
                IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'document_update_policies_document_type_key') THEN
                    ALTER TABLE document_update_policies DROP CONSTRAINT document_update_policies_document_type_key;
                END IF;
                IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uk_doc_update_policy_workspace_type') THEN
                    ALTER TABLE document_update_policies ADD CONSTRAINT uk_doc_update_policy_workspace_type
                        UNIQUE (workspace_id, document_type);
                END IF;
                IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uk_doc_templates_type') THEN
                    ALTER TABLE doc_templates DROP CONSTRAINT uk_doc_templates_type;
                END IF;
            END $$;
        """);

        // 4. Partial unique indexes for doc_templates + FK & composite indexes (Supabase Postgres best practices)
        execQuietly("CREATE UNIQUE INDEX IF NOT EXISTS uk_doc_templates_global_type ON doc_templates(type) WHERE workspace_id IS NULL");
        execQuietly("CREATE UNIQUE INDEX IF NOT EXISTS uk_doc_templates_ws_type ON doc_templates(workspace_id, type) WHERE workspace_id IS NOT NULL");

        execQuietly("CREATE INDEX IF NOT EXISTS idx_users_workspace_id ON users(workspace_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_users_status ON users(status)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_users_role_id ON users(role_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_users_github_user_id ON users(github_user_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_workspace_members_user_id ON workspace_members(user_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_doc_collections_workspace_id ON doc_collections(workspace_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_ci_tokens_workspace_id ON ci_tokens(workspace_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_ci_tokens_repo_id ON ci_tokens(repository_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_audit_logs_workspace_created ON audit_logs(workspace_id, created_at DESC)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_jobs_workspace_status ON jobs(workspace_id, status)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_ws_time ON webhook_deliveries(workspace_id, delivered_at DESC)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_documents_repo_id ON documents(repo_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_documents_collection_id ON documents(collection_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_document_versions_doc_id ON document_versions(doc_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_reviews_doc_id ON reviews(doc_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_code_entities_repository_id ON code_entities(repository_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_pull_requests_repository_id ON pull_requests(repository_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_commits_repository_id ON commits(repository_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_doc_change_alerts_repo_status ON document_change_alerts(repository_id, status)");
        execQuietly("""
                CREATE TABLE IF NOT EXISTS drift_alerts (
                    alert_id BIGSERIAL PRIMARY KEY,
                    repo_id BIGINT NOT NULL,
                    pr_number INTEGER,
                    file_path VARCHAR(500) NOT NULL DEFAULT '',
                    severity VARCHAR(50) NOT NULL DEFAULT 'MEDIUM',
                    diff_snippet TEXT,
                    status VARCHAR(50) NOT NULL DEFAULT 'OPEN',
                    document_id BIGINT,
                    method_name VARCHAR(255),
                    change_type VARCHAR(100),
                    draft_version_id BIGINT,
                    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
                    resolved_at TIMESTAMPTZ
                )
                """);
        execQuietly("ALTER TABLE IF EXISTS drift_alerts ADD COLUMN IF NOT EXISTS document_id BIGINT");
        execQuietly("ALTER TABLE IF EXISTS drift_alerts ADD COLUMN IF NOT EXISTS method_name VARCHAR(255)");
        execQuietly("ALTER TABLE IF EXISTS drift_alerts ADD COLUMN IF NOT EXISTS change_type VARCHAR(100)");
        execQuietly("ALTER TABLE IF EXISTS drift_alerts ADD COLUMN IF NOT EXISTS draft_version_id BIGINT");
        execQuietly("ALTER TABLE IF EXISTS drift_alerts ADD COLUMN IF NOT EXISTS resolved_at TIMESTAMPTZ");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_drift_alerts_repo_id ON drift_alerts(repo_id)");
        execQuietly("""
                CREATE TABLE IF NOT EXISTS changelogs (
                    id BIGSERIAL PRIMARY KEY,
                    document_id BIGINT NOT NULL,
                    version_id BIGINT,
                    actor_id BIGINT,
                    actor_role VARCHAR(50),
                    change_summary TEXT NOT NULL,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """);
        execQuietly("CREATE INDEX IF NOT EXISTS idx_changelogs_document_id ON changelogs(document_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_doc_change_policies_workspace_id ON document_change_policies(workspace_id)");
        execQuietly("CREATE INDEX IF NOT EXISTS idx_manager_delegations_workspace_id ON manager_approval_delegations(workspace_id)");

        // 5. Sync sequences after explicit seed IDs (prevents duplicate PK on inserts)
        execQuietly("SELECT setval(pg_get_serial_sequence('workspaces', 'workspace_id'), COALESCE((SELECT MAX(workspace_id) FROM workspaces), 1), true)");
        execQuietly("SELECT setval(pg_get_serial_sequence('roles', 'role_id'), COALESCE((SELECT MAX(role_id) FROM roles), 1), true)");
        execQuietly("SELECT setval(pg_get_serial_sequence('users', 'user_id'), COALESCE((SELECT MAX(user_id) FROM users), 1), true)");
        execQuietly("SELECT setval(pg_get_serial_sequence('document_versions', 'version_id'), COALESCE((SELECT MAX(version_id) FROM document_versions), 1), true)");
        execQuietly("SELECT setval(pg_get_serial_sequence('reviews', 'review_id'), COALESCE((SELECT MAX(review_id) FROM reviews), 1), true)");
        execQuietly("SELECT setval(pg_get_serial_sequence('changelogs', 'id'), COALESCE((SELECT MAX(id) FROM changelogs), 1), true)");
        execQuietly("SELECT setval(pg_get_serial_sequence('audit_logs', 'log_id'), COALESCE((SELECT MAX(log_id) FROM audit_logs), 1), true)");
        execQuietly("SELECT setval(pg_get_serial_sequence('document_change_alerts', 'alert_id'), COALESCE((SELECT MAX(alert_id) FROM document_change_alerts), 1), true)");
        execQuietly("SELECT setval(pg_get_serial_sequence('drift_alerts', 'alert_id'), COALESCE((SELECT MAX(alert_id) FROM drift_alerts), 1), true)");

        // 6. Zero-breakage idempotent data backfills
        // Only backfill users.role_id & users.workspace_id where a workspace_members row already exists,
        // preserving deliberate Admin unassignments (0 rows in workspace_members) and seeded test user_id=1.
        execQuietly("""
            UPDATE users u
            SET role_id = (
                SELECT wm.role_id FROM workspace_members wm
                WHERE wm.user_id = u.user_id
                ORDER BY wm.workspace_id ASC
                LIMIT 1
            )
            WHERE u.role_id IS NULL
              AND EXISTS (SELECT 1 FROM workspace_members wm WHERE wm.user_id = u.user_id)
        """);
        execQuietly("""
            UPDATE users u
            SET workspace_id = (
                SELECT wm.workspace_id FROM workspace_members wm
                WHERE wm.user_id = u.user_id
                ORDER BY wm.workspace_id ASC
                LIMIT 1
            )
            WHERE u.workspace_id IS NULL
              AND UPPER(u.status) = 'ACTIVE'
              AND EXISTS (SELECT 1 FROM workspace_members wm WHERE wm.user_id = u.user_id)
        """);
        execQuietly("""
            UPDATE users u
            SET github_user_id = COALESCE(u.github_user_id, gc.github_user_id),
                github_username = COALESCE(u.github_username, gc.github_username)
            FROM (
                SELECT DISTINCT ON (user_id) user_id, github_user_id, github_username
                FROM github_connections
                ORDER BY user_id, updated_at DESC NULLS LAST
            ) gc
            WHERE u.user_id = gc.user_id
              AND (u.github_user_id IS NULL OR u.github_username IS NULL)
        """);
        execQuietly("""
            UPDATE ci_tokens t
            SET workspace_id = r.workspace_id
            FROM repositories r
            WHERE t.repository_id = r.repository_id
              AND t.workspace_id <> r.workspace_id
        """);
        execQuietly("""
            UPDATE webhook_deliveries w
            SET workspace_id = r.workspace_id
            FROM repositories r
            WHERE w.repository_id = r.repository_id
              AND w.workspace_id IS NULL
        """);
        execQuietly("""
            UPDATE audit_logs a
            SET workspace_id = u.workspace_id
            FROM users u
            WHERE a.user_id = u.user_id
              AND a.workspace_id IS NULL
              AND u.workspace_id IS NOT NULL
        """);
        execQuietly("UPDATE jobs SET workspace_id = 1 WHERE workspace_id IS NULL");

        // 7. Clean up orphan drift alerts (repos with no active non-frozen document) & unescape legacy HTML entities
        execQuietly("""
            DELETE FROM document_change_alerts
            WHERE document_id IS NULL
               OR document_id NOT IN (
                   SELECT doc_id FROM documents WHERE COALESCE(is_frozen, FALSE) = FALSE
               )
        """);
        execQuietly("""
            DELETE FROM drift_alerts
            WHERE document_id IS NULL
               OR document_id NOT IN (
                   SELECT doc_id FROM documents WHERE COALESCE(is_frozen, FALSE) = FALSE
               )
        """);
        cleanupLegacyHtmlEntities();

        // 8. Enable Row-Level Security on all public tables (PostgreSQL/Supabase PostgREST protection)
        execQuietly("""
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
        """);
    }

    private void cleanupLegacyHtmlEntities() {
        try {
            var chunks = jdbcTemplate.queryForList(
                    "SELECT chunk_id, content FROM knowledge_chunks WHERE content LIKE '%&#%' OR content ~ '&[A-Za-z]{2,10};'");
            for (var row : chunks) {
                Long chunkId = ((Number) row.get("chunk_id")).longValue();
                String raw = row.get("content") != null ? String.valueOf(row.get("content")) : "";
                String clean = org.springframework.web.util.HtmlUtils.htmlUnescape(raw).replace('\u00A0', ' ');
                if (!clean.equals(raw)) {
                    jdbcTemplate.update("UPDATE knowledge_chunks SET content = ? WHERE chunk_id = ?", clean, chunkId);
                }
            }

            var dirtyDocIds = jdbcTemplate.queryForList(
                    "SELECT DISTINCT doc_id FROM document_versions WHERE content LIKE '%&#%' OR content ~ '&[A-Za-z]{2,10};'",
                    Long.class);
            for (Long docId : dirtyDocIds) {
                var versions = jdbcTemplate.queryForList(
                        "SELECT version_id, version_num, content, actor_role, trigger_type FROM document_versions WHERE doc_id = ? ORDER BY version_num ASC",
                        docId);
                String prevHash = com.example.livingdocs_backend.domain.util.HashUtils.GENESIS_HASH;
                for (var v : versions) {
                    Long versionId = ((Number) v.get("version_id")).longValue();
                    int verNum = ((Number) v.get("version_num")).intValue();
                    String raw = v.get("content") != null ? String.valueOf(v.get("content")) : "";
                    String clean = org.springframework.web.util.HtmlUtils.htmlUnescape(raw).replace('\u00A0', ' ');
                    String role = v.get("actor_role") != null ? String.valueOf(v.get("actor_role")) : "DEV";
                    String trigger = v.get("trigger_type") != null ? String.valueOf(v.get("trigger_type")) : "MANUAL";
                    String newHash = com.example.livingdocs_backend.domain.util.HashUtils.calculateVersionHash(
                            prevHash, verNum, clean, role, trigger);
                    jdbcTemplate.update(
                            "UPDATE document_versions SET content = ?, prev_hash = ?, hash = ? WHERE version_id = ?",
                            clean, prevHash, newHash, versionId);
                    prevHash = newHash;
                }
            }
        } catch (Exception ex) {
            log.debug("[DatabaseSchemaBootstrap] Bỏ qua cleanupLegacyHtmlEntities: {}", ex.getMessage());
        }
    }

    private void execQuietly(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception ex) {
            log.debug("[DatabaseSchemaBootstrap] Skipped statement ({}): {}",
                    sql.length() > 80 ? sql.substring(0, 80) + "..." : sql,
                    ex.getMessage());
        }
    }
}
