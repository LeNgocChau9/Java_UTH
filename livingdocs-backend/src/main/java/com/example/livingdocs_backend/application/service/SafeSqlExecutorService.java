package com.example.livingdocs_backend.application.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.*;

/**
 * Executes validated read-only SELECT queries inside a scoped CTE isolation wrapper,
 * READ ONLY transaction, statement timeout, and 50-row cap, and formats results in Java.
 */
@Slf4j
@Service
public class SafeSqlExecutorService {

    public static final int MAX_ROWS = 50;
    public static final int MAX_CELL_CHARS = 200;
    public static final int STATEMENT_TIMEOUT_SECONDS = 3;

    private static final Set<String> SECRET_COLUMN_NAMES = Set.of(
            "password_hash", "new_password_temp", "token_hash", "access_token_encrypted",
            "token_prefix", "setting_value", "config_json", "payload_json", "secret_configured"
    );

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate readOnlyTransactionTemplate;
    private volatile Boolean postgresDatabase;

    public record ScopedQuery(String sql, List<Object> args) {
    }

    @Autowired
    public SafeSqlExecutorService(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        TransactionTemplate tt = new TransactionTemplate(transactionManager);
        tt.setReadOnly(true);
        tt.setTimeout(STATEMENT_TIMEOUT_SECONDS);
        tt.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.readOnlyTransactionTemplate = tt;
    }

    public SafeSqlExecutorService(JdbcTemplate jdbcTemplate, TransactionTemplate readOnlyTransactionTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.readOnlyTransactionTemplate = readOnlyTransactionTemplate;
    }

    public List<Map<String, Object>> executeReadOnly(SqlSafetyValidator.ValidatedSql validatedSql,
                                                     Long userId,
                                                     Long workspaceId,
                                                     Long repositoryId) {
        if (validatedSql == null) {
            throw new IllegalArgumentException("Truy vấn SQL đã xác thực không được rỗng.");
        }
        if (userId == null || workspaceId == null) {
            throw new IllegalArgumentException("Thiếu phạm vi người dùng hoặc doanh nghiệp hợp lệ để truy vấn dữ liệu.");
        }

        return runScopedQuery(validatedSql, workspaceId, repositoryId);
    }

    /**
     * Thực thi truy vấn chỉ đọc ở phạm vi toàn hệ thống (chỉ dành cho tài khoản ADMIN đã xác thực
     * ở chế độ "Tất cả doanh nghiệp").
     */
    public List<Map<String, Object>> executeReadOnlyGlobal(SqlSafetyValidator.ValidatedSql validatedSql,
                                                           Long userId,
                                                           Long repositoryId) {
        if (validatedSql == null) {
            throw new IllegalArgumentException("Truy vấn SQL đã xác thực không được rỗng.");
        }
        if (userId == null) {
            throw new IllegalArgumentException("Thiếu thông tin người dùng hợp lệ để truy vấn dữ liệu.");
        }

        return runScopedQuery(validatedSql, null, repositoryId);
    }

    private List<Map<String, Object>> runScopedQuery(SqlSafetyValidator.ValidatedSql validatedSql,
                                                     Long workspaceId,
                                                     Long repositoryId) {
        ScopedQuery scoped = buildScopedQuery(validatedSql, workspaceId, repositoryId);

        List<Map<String, Object>> rows = readOnlyTransactionTemplate.execute(status -> {
            if (isPostgres()) {
                jdbcTemplate.execute("SET LOCAL TRANSACTION READ ONLY");
                jdbcTemplate.execute("SET LOCAL statement_timeout = '3000ms'");
            }
            return jdbcTemplate.queryForList(scoped.sql(), scoped.args().toArray());
        });

        return rows != null ? rows : List.of();
    }

    public ScopedQuery buildScopedQuery(SqlSafetyValidator.ValidatedSql validatedSql,
                                        Long workspaceId,
                                        Long repositoryId) {
        List<Object> args = new ArrayList<>();
        List<String> shadowCtes = new ArrayList<>();

        for (String table : validatedSql.referencedTables()) {
            shadowCtes.add(buildShadowCte(table, workspaceId, repositoryId, args));
        }

        String rawSql = validatedSql.sql().trim();
        String finalSql;
        if (rawSql.regionMatches(true, 0, "WITH", 0, 4)
                && (rawSql.length() > 4 && Character.isWhitespace(rawSql.charAt(4)))) {
            int mainSelectIdx = findMainSelectIndexAfterWith(rawSql);
            String aiCtes = rawSql.substring(4, mainSelectIdx).trim();
            String mainSelect = rawSql.substring(mainSelectIdx).trim();

            if (shadowCtes.isEmpty()) {
                finalSql = "WITH " + aiCtes + " SELECT * FROM (" + mainSelect + ") AS _t2s_result LIMIT " + MAX_ROWS;
            } else {
                finalSql = "WITH " + String.join(", ", shadowCtes) + ", " + aiCtes
                        + " SELECT * FROM (" + mainSelect + ") AS _t2s_result LIMIT " + MAX_ROWS;
            }
        } else if (shadowCtes.isEmpty()) {
            finalSql = "SELECT * FROM (" + rawSql + ") AS _t2s_result LIMIT " + MAX_ROWS;
        } else {
            finalSql = "WITH " + String.join(", ", shadowCtes)
                    + " SELECT * FROM (" + rawSql + ") AS _t2s_result LIMIT " + MAX_ROWS;
        }

        return new ScopedQuery(finalSql, List.copyOf(args));
    }

    public String formatResultAsMarkdown(List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return "Không tìm thấy dữ liệu phù hợp trong phạm vi hiện tại.";
        }

        int rowLimit = Math.min(rows.size(), MAX_ROWS);
        List<String> columns = new ArrayList<>();
        for (String col : rows.get(0).keySet()) {
            if (!isSecretColumn(col)) {
                columns.add(col);
            }
        }
        if (columns.isEmpty()) {
            return "Không có cột dữ liệu hợp lệ để hiển thị.";
        }

        StringBuilder sb = new StringBuilder();
        if (rows.size() >= MAX_ROWS) {
            sb.append("Kết quả truy vấn (hiển thị tối đa **").append(MAX_ROWS).append("** dòng):\n\n");
        } else {
            sb.append("Tìm thấy **").append(rowLimit).append("** kết quả:\n\n");
        }

        sb.append("| ");
        for (int c = 0; c < columns.size(); c++) {
            if (c > 0) sb.append(" | ");
            sb.append(escapeCell(columns.get(c)));
        }
        sb.append(" |\n| ");
        for (int c = 0; c < columns.size(); c++) {
            if (c > 0) sb.append(" | ");
            sb.append("---");
        }
        sb.append(" |\n");

        for (int r = 0; r < rowLimit; r++) {
            Map<String, Object> row = rows.get(r);
            sb.append("| ");
            for (int c = 0; c < columns.size(); c++) {
                if (c > 0) sb.append(" | ");
                Object val = row.get(columns.get(c));
                sb.append(formatCell(val));
            }
            sb.append(" |\n");
        }
        return sb.toString().trim();
    }

    private String buildShadowCte(String table, Long workspaceId, Long repositoryId, List<Object> args) {
        if (workspaceId == null) {
            return switch (table) {
                case "roles", "supported_languages", "workspaces", "workspace_members",
                        "doc_templates", "document_template_versions", "doc_collections",
                        "document_update_policies", "manager_approval_policies",
                        "manager_approval_delegations", "jobs" ->
                        table + " AS (SELECT t.* FROM public." + table + " t)";
                case "v_member_directory" ->
                        "v_member_directory AS (SELECT u.user_id, u.full_name, u.email, u.status, u.workspace_id, u.github_username, r.role_name, u.created_at FROM public.users u LEFT JOIN public.roles r ON r.role_id = u.role_id)";
                case "repositories" -> {
                    if (repositoryId != null) {
                        args.add(repositoryId);
                        yield "repositories AS (SELECT r.* FROM public.repositories r WHERE r.repository_id = ?)";
                    }
                    yield "repositories AS (SELECT r.* FROM public.repositories r)";
                }
                case "documents" -> {
                    if (repositoryId != null) {
                        args.add(repositoryId);
                        yield "documents AS (SELECT d.* FROM public.documents d WHERE d.repo_id = ?)";
                    }
                    yield "documents AS (SELECT d.* FROM public.documents d)";
                }
                case "pull_requests", "commits", "code_entities", "document_change_alerts", "v_unified_drift_alerts" -> {
                    if (repositoryId != null) {
                        args.add(repositoryId);
                        yield table + " AS (SELECT t.* FROM public." + table + " t WHERE t.repository_id = ?)";
                    }
                    yield table + " AS (SELECT t.* FROM public." + table + " t)";
                }
                case "drift_alerts" -> {
                    if (repositoryId != null) {
                        args.add(repositoryId);
                        yield "drift_alerts AS (SELECT da.* FROM public.drift_alerts da WHERE da.repo_id = ?)";
                    }
                    yield "drift_alerts AS (SELECT da.* FROM public.drift_alerts da)";
                }
                case "knowledge_chunks" ->
                        "knowledge_chunks AS (SELECT kc.chunk_id, kc.repository_id, kc.document_id, kc.source_path, kc.content, kc.commit_hash, kc.created_at FROM public.knowledge_chunks kc)";
                case "document_versions", "reviews", "doc_code_links", "changelogs", "review_comments",
                        "document_change_policies", "webhook_deliveries" ->
                        table + " AS (SELECT t.* FROM public." + table + " t)";
                default -> throw new IllegalArgumentException("Bảng '" + table + "' không được hỗ trợ cô lập phạm vi.");
            };
        }

        return switch (table) {
            case "workspaces" -> {
                args.add(workspaceId);
                yield "workspaces AS (SELECT w.* FROM public.workspaces w WHERE w.workspace_id = ?)";
            }
            case "roles" -> "roles AS (SELECT r.* FROM public.roles r)";
            case "supported_languages" -> "supported_languages AS (SELECT sl.* FROM public.supported_languages sl)";
            case "workspace_members" -> {
                args.add(workspaceId);
                yield "workspace_members AS (SELECT wm.* FROM public.workspace_members wm WHERE wm.workspace_id = ?)";
            }
            case "v_member_directory" -> {
                args.add(workspaceId);
                yield "v_member_directory AS (SELECT u.user_id, u.full_name, u.email, u.status, u.workspace_id, u.github_username, r.role_name, u.created_at FROM public.users u LEFT JOIN public.roles r ON r.role_id = u.role_id WHERE u.workspace_id = ?)";
            }
            case "repositories" -> {
                args.add(workspaceId);
                if (repositoryId != null) {
                    args.add(repositoryId);
                    yield "repositories AS (SELECT r.* FROM public.repositories r WHERE r.workspace_id = ? AND r.repository_id = ?)";
                }
                yield "repositories AS (SELECT r.* FROM public.repositories r WHERE r.workspace_id = ?)";
            }
            case "documents" -> {
                args.add(workspaceId);
                if (repositoryId != null) {
                    args.add(repositoryId);
                    yield "documents AS (SELECT d.* FROM public.documents d INNER JOIN public.repositories r ON r.repository_id = d.repo_id WHERE r.workspace_id = ? AND d.repo_id = ?)";
                }
                yield "documents AS (SELECT d.* FROM public.documents d INNER JOIN public.repositories r ON r.repository_id = d.repo_id WHERE r.workspace_id = ?)";
            }
            case "pull_requests", "commits", "code_entities", "document_change_alerts", "v_unified_drift_alerts" -> {
                args.add(workspaceId);
                if (repositoryId != null) {
                    args.add(repositoryId);
                    yield table + " AS (SELECT t.* FROM public." + table + " t INNER JOIN public.repositories r ON r.repository_id = t.repository_id WHERE r.workspace_id = ? AND t.repository_id = ?)";
                }
                yield table + " AS (SELECT t.* FROM public." + table + " t INNER JOIN public.repositories r ON r.repository_id = t.repository_id WHERE r.workspace_id = ?)";
            }
            case "drift_alerts" -> {
                args.add(workspaceId);
                if (repositoryId != null) {
                    args.add(repositoryId);
                    yield "drift_alerts AS (SELECT da.* FROM public.drift_alerts da INNER JOIN public.repositories r ON r.repository_id = da.repo_id WHERE r.workspace_id = ? AND da.repo_id = ?)";
                }
                yield "drift_alerts AS (SELECT da.* FROM public.drift_alerts da INNER JOIN public.repositories r ON r.repository_id = da.repo_id WHERE r.workspace_id = ?)";
            }
            case "knowledge_chunks" -> {
                args.add(workspaceId);
                if (repositoryId != null) {
                    args.add(repositoryId);
                    yield "knowledge_chunks AS (SELECT kc.chunk_id, kc.repository_id, kc.document_id, kc.source_path, kc.content, kc.commit_hash, kc.created_at FROM public.knowledge_chunks kc LEFT JOIN public.documents d ON d.doc_id = kc.document_id INNER JOIN public.repositories r ON r.repository_id = COALESCE(kc.repository_id, d.repo_id) WHERE r.workspace_id = ? AND r.repository_id = ?)";
                }
                yield "knowledge_chunks AS (SELECT kc.chunk_id, kc.repository_id, kc.document_id, kc.source_path, kc.content, kc.commit_hash, kc.created_at FROM public.knowledge_chunks kc LEFT JOIN public.documents d ON d.doc_id = kc.document_id INNER JOIN public.repositories r ON r.repository_id = COALESCE(kc.repository_id, d.repo_id) WHERE r.workspace_id = ?)";
            }
            case "document_versions", "reviews" -> {
                args.add(workspaceId);
                if (repositoryId != null) {
                    args.add(repositoryId);
                    yield table + " AS (SELECT t.* FROM public." + table + " t INNER JOIN public.documents d ON d.doc_id = t.doc_id INNER JOIN public.repositories r ON r.repository_id = d.repo_id WHERE r.workspace_id = ? AND d.repo_id = ?)";
                }
                yield table + " AS (SELECT t.* FROM public." + table + " t INNER JOIN public.documents d ON d.doc_id = t.doc_id INNER JOIN public.repositories r ON r.repository_id = d.repo_id WHERE r.workspace_id = ?)";
            }
            case "doc_code_links", "changelogs" -> {
                args.add(workspaceId);
                if (repositoryId != null) {
                    args.add(repositoryId);
                    yield table + " AS (SELECT t.* FROM public." + table + " t INNER JOIN public.documents d ON d.doc_id = t.document_id INNER JOIN public.repositories r ON r.repository_id = d.repo_id WHERE r.workspace_id = ? AND d.repo_id = ?)";
                }
                yield table + " AS (SELECT t.* FROM public." + table + " t INNER JOIN public.documents d ON d.doc_id = t.document_id INNER JOIN public.repositories r ON r.repository_id = d.repo_id WHERE r.workspace_id = ?)";
            }
            case "review_comments" -> {
                args.add(workspaceId);
                if (repositoryId != null) {
                    args.add(repositoryId);
                    yield "review_comments AS (SELECT rc.* FROM public.review_comments rc LEFT JOIN public.reviews rv ON rv.review_id = rc.review_id INNER JOIN public.documents d ON d.doc_id = COALESCE(rc.doc_id, rv.doc_id) INNER JOIN public.repositories r ON r.repository_id = d.repo_id WHERE r.workspace_id = ? AND d.repo_id = ?)";
                }
                yield "review_comments AS (SELECT rc.* FROM public.review_comments rc LEFT JOIN public.reviews rv ON rv.review_id = rc.review_id INNER JOIN public.documents d ON d.doc_id = COALESCE(rc.doc_id, rv.doc_id) INNER JOIN public.repositories r ON r.repository_id = d.repo_id WHERE r.workspace_id = ?)";
            }
            case "doc_templates" -> {
                args.add(workspaceId);
                yield "doc_templates AS (SELECT dt.* FROM public.doc_templates dt WHERE dt.workspace_id = ? OR dt.workspace_id IS NULL)";
            }
            case "document_template_versions" -> {
                args.add(workspaceId);
                yield "document_template_versions AS (SELECT dtv.* FROM public.document_template_versions dtv INNER JOIN public.doc_templates dt ON dt.id = dtv.template_id WHERE dt.workspace_id = ? OR dt.workspace_id IS NULL)";
            }
            case "document_change_policies", "webhook_deliveries" -> {
                args.add(workspaceId);
                if (repositoryId != null) {
                    args.add(repositoryId);
                    yield table + " AS (SELECT t.* FROM public." + table + " t WHERE t.workspace_id = ? AND (t.repository_id IS NULL OR t.repository_id = ?))";
                }
                yield table + " AS (SELECT t.* FROM public." + table + " t WHERE t.workspace_id = ?)";
            }
            case "doc_collections", "document_update_policies", "manager_approval_policies",
                    "manager_approval_delegations", "jobs" -> {
                args.add(workspaceId);
                yield table + " AS (SELECT t.* FROM public." + table + " t WHERE t.workspace_id = ?)";
            }
            default -> throw new IllegalArgumentException("Bảng '" + table + "' không được hỗ trợ cô lập phạm vi.");
        };
    }

    private int findMainSelectIndexAfterWith(String sql) {
        int depth = 0;
        boolean inQuote = false;
        boolean inDoubleQuote = false;
        int len = sql.length();
        for (int i = 4; i < len; i++) {
            char ch = sql.charAt(i);
            if (ch == '\'' && !inDoubleQuote) {
                if (inQuote && i + 1 < len && sql.charAt(i + 1) == '\'') {
                    i++;
                    continue;
                }
                inQuote = !inQuote;
            } else if (ch == '"' && !inQuote) {
                inDoubleQuote = !inDoubleQuote;
            } else if (!inQuote && !inDoubleQuote) {
                if (ch == '(') {
                    depth++;
                } else if (ch == ')') {
                    depth--;
                } else if (depth == 0 && (ch == 'S' || ch == 's') && sql.regionMatches(true, i, "SELECT", 0, 6)) {
                    boolean prevBoundary = i == 0 || Character.isWhitespace(sql.charAt(i - 1)) || sql.charAt(i - 1) == ')';
                    boolean nextBoundary = i + 6 < len && Character.isWhitespace(sql.charAt(i + 6));
                    if (prevBoundary && nextBoundary) {
                        return i;
                    }
                }
            }
        }
        throw new IllegalArgumentException("Không tìm thấy mệnh đề SELECT chính sau WITH.");
    }

    private boolean isPostgres() {
        Boolean cached = this.postgresDatabase;
        if (cached != null) {
            return cached;
        }
        boolean pg = false;
        try {
            DataSource ds = jdbcTemplate != null ? jdbcTemplate.getDataSource() : null;
            if (ds != null) {
                try (Connection conn = ds.getConnection()) {
                    String name = conn.getMetaData().getDatabaseProductName();
                    pg = name != null && name.toLowerCase(Locale.ROOT).contains("postgres");
                }
            }
        } catch (Exception ex) {
            log.debug("[SafeSqlExecutorService] Không xác định được loại CSDL: {}", ex.getMessage());
        }
        this.postgresDatabase = pg;
        return pg;
    }

    private static boolean isSecretColumn(String col) {
        return col != null && SECRET_COLUMN_NAMES.contains(col.trim().toLowerCase(Locale.ROOT));
    }

    private static String formatCell(Object val) {
        if (val == null) {
            return "—";
        }
        return escapeCell(String.valueOf(val));
    }

    private static String escapeCell(String raw) {
        String flat = raw.replace("\r\n", " ").replace("\n", " ").replace("\r", " ").replace("|", "\\|").trim();
        if (flat.length() > MAX_CELL_CHARS) {
            return flat.substring(0, MAX_CELL_CHARS - 3) + "...";
        }
        return flat;
    }
}
