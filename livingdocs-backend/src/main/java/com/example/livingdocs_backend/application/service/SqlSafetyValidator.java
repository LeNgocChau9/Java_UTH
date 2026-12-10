package com.example.livingdocs_backend.application.service;

import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Pure-Java single-pass SQL lexer and structural read-only safety validator.
 * Zero external parser dependencies (no JSqlParser).
 */
@Service
public class SqlSafetyValidator {

    public static final int MAX_SQL_LENGTH = 8000;
    private static final int MAX_PAREN_DEPTH = 64;

    public static final Set<String> ALLOWED_TABLES = Set.of(
            "workspaces",
            "roles",
            "supported_languages",
            "workspace_members",
            "v_member_directory",
            "repositories",
            "pull_requests",
            "commits",
            "code_entities",
            "doc_templates",
            "document_template_versions",
            "doc_collections",
            "documents",
            "document_versions",
            "reviews",
            "review_comments",
            "doc_code_links",
            "changelogs",
            "document_change_alerts",
            "drift_alerts",
            "v_unified_drift_alerts",
            "document_change_policies",
            "document_update_policies",
            "manager_approval_policies",
            "manager_approval_delegations",
            "knowledge_chunks",
            "jobs",
            "webhook_deliveries"
    );

    private static final Set<String> FORBIDDEN_KEYWORDS = Set.of(
            "insert", "update", "delete", "merge", "upsert", "replace",
            "drop", "alter", "truncate", "create", "grant", "revoke",
            "copy", "into", "returning", "execute", "exec", "call",
            "do", "set", "show", "reset", "listen", "notify", "unlisten",
            "vacuum", "analyze", "cluster", "reindex", "lock", "prepare",
            "deallocate", "begin", "start", "commit", "rollback", "savepoint",
            "release", "explain", "discard", "comment", "security", "owner",
            "rename", "share", "key", "recursive", "lateral", "values"
    );

    private static final Set<String> FORBIDDEN_IDENTIFIERS = Set.of(
            "information_schema", "pg_catalog", "pg_toast", "pg_temp", "pg_roles",
            "query_to_xml", "current_setting", "set_config", "inet_server_addr",
            "inet_client_addr", "txid_current", "version", "current_database",
            "current_user", "session_user",
            "password_hash", "new_password_temp", "token_hash", "access_token_encrypted",
            "token_prefix", "setting_value", "config_json", "secret_configured", "payload_json",
            "github_connections", "ci_tokens", "password_reset_tokens", "password_reset_requests",
            "admin_settings", "external_integrations", "audit_logs", "user_notification_preferences",
            "chat_conversations", "chat_messages", "chat_message_queue", "notifications"
    );

    private static final Set<String> FROM_TERMINATORS = Set.of(
            "where", "group", "having", "order", "limit", "offset", "fetch",
            "for", "union", "intersect", "except", "on", "using", "window"
    );

    private static final Pattern PREFIXED_LITERAL_PREFIXES = Pattern.compile("^(?:e|x|b|n)$", Pattern.CASE_INSENSITIVE);

    public record ValidatedSql(
            String sql,
            List<String> referencedTables,
            Set<String> cteAliases
    ) {
    }

    private enum TokenType {
        WORD,
        QUOTED_IDENT,
        STRING,
        NUMBER,
        DOT,
        COMMA,
        LPAREN,
        RPAREN,
        OP
    }

    private record Token(TokenType type, String text) {
        String lower() {
            return text.toLowerCase(Locale.ROOT);
        }

        boolean isWordOrQuoted() {
            return type == TokenType.WORD || type == TokenType.QUOTED_IDENT;
        }
    }

    public ValidatedSql validate(String rawSql) {
        if (rawSql == null || rawSql.trim().isEmpty()) {
            throw new IllegalArgumentException("Truy vấn SQL không được để trống.");
        }
        String sql = rawSql.trim();
        if (sql.length() > MAX_SQL_LENGTH) {
            throw new IllegalArgumentException("Truy vấn SQL vượt quá giới hạn độ dài cho phép.");
        }

        List<Token> tokens = tokenize(sql);
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("Truy vấn SQL không hợp lệ.");
        }

        // Check every token for forbidden keywords, system catalogs, and sensitive identifiers
        for (int i = 0; i < tokens.size(); i++) {
            Token tok = tokens.get(i);
            if (tok.isWordOrQuoted()) {
                String lower = tok.lower();
                if (FORBIDDEN_KEYWORDS.contains(lower)) {
                    throw new IllegalArgumentException("Chỉ cho phép truy vấn đọc SELECT; từ khóa '" + tok.text() + "' bị từ chối.");
                }
                if (FORBIDDEN_IDENTIFIERS.contains(lower)
                        || lower.startsWith("pg_")
                        || lower.startsWith("lo_")
                        || lower.startsWith("dblink")) {
                    throw new IllegalArgumentException("Truy cập bảng, hàm hệ thống hoặc cột nhạy cảm '" + tok.text() + "' bị từ chối.");
                }
                if ("public".equals(lower) && i + 1 < tokens.size() && tokens.get(i + 1).type() == TokenType.DOT) {
                    throw new IllegalArgumentException("Không cho phép chỉ định schema 'public.' trong truy vấn.");
                }
            }
        }

        Token first = tokens.get(0);
        if (first.type() != TokenType.WORD || (!"select".equals(first.lower()) && !"with".equals(first.lower()))) {
            throw new IllegalArgumentException("Chỉ cho phép truy vấn bắt đầu bằng SELECT hoặc WITH ... SELECT.");
        }

        Set<String> cteAliases = new LinkedHashSet<>();
        int scanStartIndex = 0;
        if ("with".equals(first.lower())) {
            scanStartIndex = parseCteHeader(tokens, cteAliases);
        }

        List<String> referencedTables = validateAndCollectTableRefs(tokens, cteAliases);
        if (scanStartIndex >= tokens.size()) {
            throw new IllegalArgumentException("Truy vấn WITH phải kết thúc bằng câu lệnh SELECT chính.");
        }

        return new ValidatedSql(sql, List.copyOf(referencedTables), Set.copyOf(cteAliases));
    }

    public static Set<String> allowedTablesForRole(String role) {
        String norm = role != null ? role.trim().toUpperCase(Locale.ROOT) : "DEVELOPER";
        if (norm.startsWith("ROLE_")) {
            norm = norm.substring(5);
        }
        return switch (norm) {
            case "ADMIN" -> ALLOWED_TABLES;
            case "MANAGER", "TECH_LEAD" -> Set.of(
                    "repositories", "pull_requests", "commits", "code_entities",
                    "doc_templates", "document_template_versions", "doc_collections",
                    "documents", "document_versions", "reviews", "review_comments",
                    "doc_code_links", "changelogs", "document_change_alerts",
                    "drift_alerts", "v_unified_drift_alerts", "document_change_policies",
                    "document_update_policies", "manager_approval_policies",
                    "manager_approval_delegations", "knowledge_chunks", "jobs",
                    "workspace_members", "v_member_directory"
            );
            case "STAFF" -> Set.of(
                    "repositories", "doc_templates", "doc_collections",
                    "documents", "document_versions", "reviews", "review_comments",
                    "changelogs", "document_change_alerts", "drift_alerts",
                    "v_unified_drift_alerts", "knowledge_chunks"
            );
            default -> Set.of(
                    "repositories", "pull_requests", "commits", "code_entities",
                    "documents", "document_versions", "doc_code_links",
                    "changelogs", "document_change_alerts", "drift_alerts",
                    "v_unified_drift_alerts", "knowledge_chunks", "jobs"
            );
        };
    }

    public ValidatedSql validateForRole(String rawSql, String role) {
        ValidatedSql validated = validate(rawSql);
        Set<String> roleAllowed = allowedTablesForRole(role);
        for (String table : validated.referencedTables()) {
            if (!roleAllowed.contains(table)) {
                throw new SecurityException("Vai trò " + (role != null ? role : "DEVELOPER")
                        + " không được phép truy vấn bảng '" + table + "'.");
            }
        }
        return validated;
    }

    private int parseCteHeader(List<Token> tokens, Set<String> cteAliases) {
        int i = 1; // after WITH
        while (i < tokens.size()) {
            Token nameTok = tokens.get(i);
            if (!nameTok.isWordOrQuoted()) {
                throw new IllegalArgumentException("Cú pháp CTE WITH không hợp lệ.");
            }
            String cteName = nameTok.lower();
            if (ALLOWED_TABLES.contains(cteName) || FORBIDDEN_KEYWORDS.contains(cteName) || cteName.startsWith("_t2s")) {
                throw new IllegalArgumentException("Tên CTE '" + nameTok.text() + "' xung đột với bảng được bảo vệ.");
            }
            cteAliases.add(cteName);
            i++;

            // Optional column alias list: cte_name(col1, col2)
            if (i < tokens.size() && tokens.get(i).type() == TokenType.LPAREN) {
                i = skipBalancedParens(tokens, i);
            }

            if (i >= tokens.size() || tokens.get(i).type() != TokenType.WORD || !"as".equals(tokens.get(i).lower())) {
                throw new IllegalArgumentException("Cú pháp CTE WITH thiếu từ khóa AS.");
            }
            i++;

            // Optional MATERIALIZED / NOT MATERIALIZED
            if (i < tokens.size() && tokens.get(i).type() == TokenType.WORD && "not".equals(tokens.get(i).lower())) {
                i++;
            }
            if (i < tokens.size() && tokens.get(i).type() == TokenType.WORD && "materialized".equals(tokens.get(i).lower())) {
                i++;
            }

            if (i >= tokens.size() || tokens.get(i).type() != TokenType.LPAREN) {
                throw new IllegalArgumentException("Cú pháp CTE WITH thiếu khối ngoặc đơn (...).");
            }
            i = skipBalancedParens(tokens, i);

            if (i < tokens.size() && tokens.get(i).type() == TokenType.COMMA) {
                i++;
                continue;
            }
            break;
        }

        if (i >= tokens.size() || tokens.get(i).type() != TokenType.WORD || !"select".equals(tokens.get(i).lower())) {
            throw new IllegalArgumentException("Truy vấn WITH bắt buộc phải có lệnh SELECT chính.");
        }
        return i;
    }

    private int skipBalancedParens(List<Token> tokens, int openIdx) {
        int depth = 0;
        for (int i = openIdx; i < tokens.size(); i++) {
            TokenType t = tokens.get(i).type();
            if (t == TokenType.LPAREN) {
                depth++;
            } else if (t == TokenType.RPAREN) {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
        }
        throw new IllegalArgumentException("Dấu ngoặc đơn trong truy vấn SQL không cân xứng.");
    }

    private List<String> validateAndCollectTableRefs(List<Token> tokens, Set<String> cteAliases) {
        List<String> referencedTables = new ArrayList<>();
        Set<String> seenTables = new HashSet<>();

        boolean[] hasSelectAtDepth = new boolean[MAX_PAREN_DEPTH];
        boolean[] inFromAtDepth = new boolean[MAX_PAREN_DEPTH];
        boolean[] expectTableAtDepth = new boolean[MAX_PAREN_DEPTH];
        int depth = 0;

        for (int i = 0; i < tokens.size(); i++) {
            Token tok = tokens.get(i);
            TokenType type = tok.type();

            if (type == TokenType.LPAREN) {
                if (expectTableAtDepth[depth]) {
                    // Subquery inside FROM / JOIN: clear expectTableAtDepth at outer depth
                    expectTableAtDepth[depth] = false;
                }
                depth++;
                if (depth >= MAX_PAREN_DEPTH) {
                    throw new IllegalArgumentException("Độ sâu lồng nhau của truy vấn vượt quá giới hạn.");
                }
                hasSelectAtDepth[depth] = false;
                inFromAtDepth[depth] = false;
                expectTableAtDepth[depth] = false;
                continue;
            }

            if (type == TokenType.RPAREN) {
                if (expectTableAtDepth[depth]) {
                    throw new IllegalArgumentException("Thiếu tên bảng trong mệnh đề FROM/JOIN.");
                }
                depth--;
                if (depth < 0) {
                    throw new IllegalArgumentException("Dấu ngoặc đơn đóng dư thừa trong truy vấn.");
                }
                continue;
            }

            if (expectTableAtDepth[depth]) {
                if (!tok.isWordOrQuoted()) {
                    throw new IllegalArgumentException("Tên bảng không hợp lệ trong mệnh đề FROM/JOIN.");
                }
                if (i + 1 < tokens.size() && tokens.get(i + 1).type() == TokenType.DOT) {
                    throw new IllegalArgumentException("Không cho phép truy cập bảng có tiền tố schema '" + tok.text() + ".'.");
                }
                String tableName = tok.lower();
                if (!ALLOWED_TABLES.contains(tableName) && !cteAliases.contains(tableName)) {
                    throw new IllegalArgumentException("Bảng '" + tok.text() + "' không nằm trong danh sách được phép truy vấn.");
                }
                if (ALLOWED_TABLES.contains(tableName) && seenTables.add(tableName)) {
                    referencedTables.add(tableName);
                }
                expectTableAtDepth[depth] = false;
                continue;
            }

            if (type == TokenType.COMMA) {
                if (inFromAtDepth[depth]) {
                    expectTableAtDepth[depth] = true;
                }
                continue;
            }

            if (type == TokenType.WORD) {
                String lower = tok.lower();
                if ("select".equals(lower)) {
                    hasSelectAtDepth[depth] = true;
                    inFromAtDepth[depth] = false;
                } else if ("from".equals(lower) && hasSelectAtDepth[depth]) {
                    inFromAtDepth[depth] = true;
                    expectTableAtDepth[depth] = true;
                } else if ("join".equals(lower)) {
                    inFromAtDepth[depth] = true;
                    expectTableAtDepth[depth] = true;
                } else if (inFromAtDepth[depth] && FROM_TERMINATORS.contains(lower)) {
                    inFromAtDepth[depth] = false;
                }
            }
        }

        if (depth != 0) {
            throw new IllegalArgumentException("Dấu ngoặc đơn trong truy vấn SQL không cân xứng.");
        }
        return referencedTables;
    }

    private List<Token> tokenize(String sql) {
        List<Token> tokens = new ArrayList<>();
        int len = sql.length();
        int i = 0;

        while (i < len) {
            char ch = sql.charAt(i);
            if (ch == '\0' || (ch < 0x20 && ch != '\t' && ch != '\n' && ch != '\r')) {
                throw new IllegalArgumentException("Truy vấn chứa ký tự điều khiển không hợp lệ.");
            }
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }

            // Reject comments outside strings
            if (ch == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                throw new IllegalArgumentException("Không cho phép chú thích SQL (--) trong truy vấn.");
            }
            if (ch == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                throw new IllegalArgumentException("Không cho phép chú thích khối (/* */) trong truy vấn.");
            }
            if (ch == '*' && i + 1 < len && sql.charAt(i + 1) == '/') {
                throw new IllegalArgumentException("Không cho phép chú thích khối (*/) trong truy vấn.");
            }
            if (ch == ';') {
                throw new IllegalArgumentException("Không cho phép dấu chấm phẩy (;) hoặc đa câu lệnh SQL.");
            }
            if (ch == '?' || ch == '$') {
                throw new IllegalArgumentException("Không cho phép tham số vị trí hoặc dollar-quoting trong truy vấn AI.");
            }
            if (ch > 0x7F) {
                throw new IllegalArgumentException("Không cho phép ký tự không phải ASCII bên ngoài chuỗi hằng.");
            }

            if (ch == '\'') {
                // Reject prefixed string literals like E'...', X'...', B'...', N'...', U&'...'
                if (!tokens.isEmpty()) {
                    Token prev = tokens.get(tokens.size() - 1);
                    if (prev.type() == TokenType.WORD && PREFIXED_LITERAL_PREFIXES.matcher(prev.text()).matches()) {
                        throw new IllegalArgumentException("Không cho phép chuỗi hằng có tiền tố đặc biệt.");
                    }
                    if (prev.type() == TokenType.OP && "&".equals(prev.text())
                            && tokens.size() >= 2
                            && tokens.get(tokens.size() - 2).type() == TokenType.WORD
                            && "u".equalsIgnoreCase(tokens.get(tokens.size() - 2).text())) {
                        throw new IllegalArgumentException("Không cho phép chuỗi Unicode thoát U&'...'.");
                    }
                }
                int start = i + 1;
                i++;
                boolean closed = false;
                while (i < len) {
                    char c = sql.charAt(i);
                    if (c == '\0' || (c < 0x20 && c != '\t' && c != '\n' && c != '\r')) {
                        throw new IllegalArgumentException("Chuỗi hằng chứa ký tự điều khiển không hợp lệ.");
                    }
                    if (c == '\'') {
                        if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        closed = true;
                        i++;
                        break;
                    }
                    i++;
                }
                if (!closed) {
                    throw new IllegalArgumentException("Chuỗi hằng SQL chưa được đóng đúng cách.");
                }
                tokens.add(new Token(TokenType.STRING, sql.substring(start, i - 1)));
                continue;
            }

            if (ch == '"') {
                int start = i + 1;
                i++;
                boolean closed = false;
                while (i < len) {
                    char c = sql.charAt(i);
                    if (c > 0x7F || c == '\0' || c < 0x20) {
                        throw new IllegalArgumentException("Định danh SQL trong ngoặc kép chứa ký tự không hợp lệ.");
                    }
                    if (c == '"') {
                        if (i + 1 < len && sql.charAt(i + 1) == '"') {
                            i += 2;
                            continue;
                        }
                        closed = true;
                        i++;
                        break;
                    }
                    i++;
                }
                if (!closed) {
                    throw new IllegalArgumentException("Định danh SQL trong ngoặc kép chưa được đóng.");
                }
                String ident = sql.substring(start, i - 1).replace("\"\"", "\"");
                if (ident.isBlank()) {
                    throw new IllegalArgumentException("Định danh SQL rỗng không hợp lệ.");
                }
                tokens.add(new Token(TokenType.QUOTED_IDENT, ident));
                continue;
            }

            if (ch == '.') {
                tokens.add(new Token(TokenType.DOT, "."));
                i++;
                continue;
            }
            if (ch == ',') {
                tokens.add(new Token(TokenType.COMMA, ","));
                i++;
                continue;
            }
            if (ch == '(') {
                tokens.add(new Token(TokenType.LPAREN, "("));
                i++;
                continue;
            }
            if (ch == ')') {
                tokens.add(new Token(TokenType.RPAREN, ")"));
                i++;
                continue;
            }

            if (Character.isLetter(ch) || ch == '_') {
                int start = i;
                while (i < len && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
                    i++;
                }
                tokens.add(new Token(TokenType.WORD, sql.substring(start, i)));
                continue;
            }

            if (Character.isDigit(ch)) {
                int start = i;
                while (i < len && (Character.isDigit(sql.charAt(i)) || sql.charAt(i) == '.')) {
                    i++;
                }
                tokens.add(new Token(TokenType.NUMBER, sql.substring(start, i)));
                continue;
            }

            tokens.add(new Token(TokenType.OP, String.valueOf(ch)));
            i++;
        }

        return tokens;
    }
}
