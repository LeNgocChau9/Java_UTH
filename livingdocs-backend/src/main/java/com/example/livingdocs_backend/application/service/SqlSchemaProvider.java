package com.example.livingdocs_backend.application.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts sanitized DDL (CREATE TABLE / CREATE VIEW only) from classpath:schema.sql
 * so Text-to-SQL AI prompts never see seed INSERT statements, BCrypt hashes, or secret tables.
 */
@Service
public class SqlSchemaProvider {

    private static final Pattern LINE_COMMENT_PATTERN = Pattern.compile("--[^\\r\\n]*");
    private static final Pattern BLOCK_COMMENT_PATTERN = Pattern.compile("/\\*[\\s\\S]*?\\*/");
    private static final Pattern DO_BLOCK_PATTERN = Pattern.compile("(?is)\\bDO\\s+\\$\\$[\\s\\S]*?\\bEND\\s+\\$\\$\\s*;?");
    private static final Pattern COLLATE_PATTERN = Pattern.compile("(?i)\\s+COLLATE\\s+pg_catalog\\.\"default\"");
    private static final Pattern CREATE_HEADER_PATTERN = Pattern.compile(
            "(?is)^CREATE\\s+(?:OR\\s+REPLACE\\s+)?(?:TABLE|VIEW)\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?([a-zA-Z0-9_.\"]+)");
    private static final Pattern SENSITIVE_COL_LINE_PATTERN = Pattern.compile(
            "(?i)\\b(password_hash|new_password_temp|token_hash|token_prefix|access_token_encrypted|"
                    + "setting_value|config_json|secret_configured|payload_json|embedding\\s+vector)\\b");

    private static final String SAFE_MEMBER_DIRECTORY_DDL = """
            CREATE TABLE IF NOT EXISTS v_member_directory (
                user_id bigint NOT NULL,
                full_name character varying(150) NOT NULL,
                email character varying(255) NOT NULL,
                status character varying(50) NOT NULL,
                workspace_id bigint,
                github_username character varying(100),
                role_name character varying(50),
                created_at timestamp with time zone
            );""";

    private final Resource schemaResource;
    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;
    private volatile String cachedSanitizedDdl;

    public SqlSchemaProvider() {
        this(new ClassPathResource("schema.sql"));
    }

    public SqlSchemaProvider(Resource schemaResource) {
        this.schemaResource = schemaResource;
    }

    public String getSanitizedSchemaDdl() {
        String cached = this.cachedSanitizedDdl;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (this.cachedSanitizedDdl == null) {
                this.cachedSanitizedDdl = loadAndSanitize();
            }
            return this.cachedSanitizedDdl;
        }
    }

    String sanitizeRawSchema(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            return "";
        }
        String cleaned = BLOCK_COMMENT_PATTERN.matcher(rawSql).replaceAll("");
        cleaned = LINE_COMMENT_PATTERN.matcher(cleaned).replaceAll("");
        cleaned = DO_BLOCK_PATTERN.matcher(cleaned).replaceAll("");
        cleaned = COLLATE_PATTERN.matcher(cleaned).replaceAll("");

        List<String> kept = new ArrayList<>();
        for (String stmt : splitStatements(cleaned)) {
            String trimmed = stmt.trim();
            Matcher m = CREATE_HEADER_PATTERN.matcher(trimmed);
            if (!m.find()) {
                continue;
            }
            String targetTable = normalizeTableName(m.group(1));
            if (!SqlSafetyValidator.ALLOWED_TABLES.contains(targetTable)) {
                continue;
            }
            String unqualified = trimmed.replaceAll("(?i)\\bpublic\\.", "");
            if (unqualified.toUpperCase(Locale.ROOT).startsWith("CREATE TABLE")) {
                unqualified = stripSensitiveColumns(unqualified);
            }
            kept.add(unqualified + ";");
        }
        if (!kept.isEmpty()) {
            kept.add(SAFE_MEMBER_DIRECTORY_DDL);
        }
        return String.join("\n\n", kept);
    }

    private String loadAndSanitize() {
        if (schemaResource != null && schemaResource.exists()) {
            try {
                String raw = schemaResource.getContentAsString(StandardCharsets.UTF_8);
                return sanitizeRawSchema(raw);
            } catch (IOException ignored) {
                // Fall through to live DB introspection
            }
        }
        String introspected = introspectFromDatabase();
        if (!introspected.isBlank()) {
            return introspected;
        }
        return SAFE_MEMBER_DIRECTORY_DDL;
    }

    private String introspectFromDatabase() {
        if (jdbcTemplate == null) {
            return "";
        }
        try {
            Map<String, List<String>> colsByTable = new LinkedHashMap<>();
            jdbcTemplate.query(
                    """
                    SELECT table_name, column_name, data_type
                    FROM information_schema.columns
                    WHERE table_schema = 'public'
                    ORDER BY table_name, ordinal_position
                    """,
                    rs -> {
                        String tbl = rs.getString("table_name");
                        String col = rs.getString("column_name");
                        String dtype = rs.getString("data_type");
                        if (tbl == null || col == null) return;
                        String normTbl = normalizeTableName(tbl);
                        String normCol = col.toLowerCase(Locale.ROOT);
                        if (!SqlSafetyValidator.ALLOWED_TABLES.contains(normTbl)) return;
                        if (normCol.contains("password") || normCol.contains("token") || normCol.contains("secret")) return;
                        colsByTable.computeIfAbsent(normTbl, k -> new ArrayList<>())
                                .add("    " + normCol + " " + (dtype != null ? dtype : "text"));
                    });
            if (colsByTable.isEmpty()) {
                return "";
            }
            List<String> ddls = new ArrayList<>();
            for (Map.Entry<String, List<String>> entry : colsByTable.entrySet()) {
                ddls.add("CREATE TABLE " + entry.getKey() + " (\n"
                        + String.join(",\n", entry.getValue()) + "\n);");
            }
            ddls.add(SAFE_MEMBER_DIRECTORY_DDL);
            return String.join("\n\n", ddls);
        } catch (Exception ex) {
            return "";
        }
    }

    private static List<String> splitStatements(String sql) {
        List<String> stmts = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '\'') {
                buf.append(ch);
                if (inQuote && i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                    buf.append('\'');
                    i++;
                    continue;
                }
                inQuote = !inQuote;
            } else if (ch == ';' && !inQuote) {
                String s = buf.toString().trim();
                if (!s.isEmpty()) {
                    stmts.add(s);
                }
                buf.setLength(0);
            } else {
                buf.append(ch);
            }
        }
        String tail = buf.toString().trim();
        if (!tail.isEmpty()) {
            stmts.add(tail);
        }
        return stmts;
    }

    private static String normalizeTableName(String raw) {
        String clean = raw.trim().replace("\"", "");
        int dot = clean.lastIndexOf('.');
        if (dot >= 0) {
            clean = clean.substring(dot + 1);
        }
        return clean.toLowerCase(Locale.ROOT);
    }

    private static String stripSensitiveColumns(String createTableStmt) {
        int open = createTableStmt.indexOf('(');
        int close = createTableStmt.lastIndexOf(')');
        if (open < 0 || close <= open) {
            return createTableStmt;
        }
        String header = createTableStmt.substring(0, open + 1);
        String body = createTableStmt.substring(open + 1, close);
        String footer = createTableStmt.substring(close);

        List<String> lines = new ArrayList<>();
        for (String line : body.split("\\r?\\n")) {
            if (line.isBlank()) {
                continue;
            }
            if (SENSITIVE_COL_LINE_PATTERN.matcher(line).find()) {
                continue;
            }
            lines.add(line);
        }
        if (!lines.isEmpty()) {
            int lastIdx = lines.size() - 1;
            String last = lines.get(lastIdx).replaceFirst("\\s+$", "");
            if (last.endsWith(",")) {
                lines.set(lastIdx, last.substring(0, last.length() - 1));
            }
        }
        return header + "\n" + String.join("\n", lines) + "\n" + footer;
    }
}
