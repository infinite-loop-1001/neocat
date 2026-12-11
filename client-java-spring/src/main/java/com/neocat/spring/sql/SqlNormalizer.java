package com.neocat.spring.sql;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * CAT 风格 SQL 归一化与 JDBC URL 脱敏工具。
 *
 * <p>规则：
 * <ul>
 *   <li>去除 SQL 注释（{@code --} 与 {@code /* ... * /}）；</li>
 *   <li>单引号字面量与独立数字/十六进制字面量替换为 {@code ?}，保留标识符内数字（如 {@code t1}、{@code order_v2}）；</li>
 *   <li>折叠 {@code IN (?, ?, ...)} 为 {@code IN (?)}；</li>
 *   <li>压缩连续空白并截断至最大 256 字符（防高基数与超长字段拒收）；</li>
 *   <li>绝不保留任何 SQL 参数值或 JDBC 连接查询串中的凭据。</li>
 * </ul>
 */
public final class SqlNormalizer {

    static final int MAX_NORMALIZED_LENGTH = 256;

    private static final Pattern IN_CLAUSE = Pattern.compile("(?i)\\bIN\\s*\\(\\s*\\?(?:\\s*,\\s*\\?)+\\s*\\)");

    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");

    private SqlNormalizer() {
    }

    public static String normalize(String rawSql) {
        if (Objects.isNull(rawSql) || rawSql.isBlank()) {
            return "UNKNOWN_SQL";
        }
        StringBuilder out = new StringBuilder(Math.min(rawSql.length(), MAX_NORMALIZED_LENGTH));
        int len = rawSql.length();
        int i = 0;
        while (i < len) {
            char c = rawSql.charAt(i);
            // 1. 单行注释 -- ...
            if (c == '-' && i + 1 < len && rawSql.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && rawSql.charAt(i) != '\n' && rawSql.charAt(i) != '\r') {
                    i++;
                }
                out.append(' ');
                continue;
            }
            // 2. 块注释 /* ... */
            if (c == '/' && i + 1 < len && rawSql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(rawSql.charAt(i) == '*' && rawSql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = i + 1 < len ? i + 2 : len;
                out.append(' ');
                continue;
            }
            // 3. 单引号字符串字面量（支持 '' 和 \' 转义）
            if (c == '\'') {
                i = skipQuoted(rawSql, i, '\'');
                out.append('?');
                continue;
            }
            // 4. 反引号标识符保留原样（如 `order_1`）
            if (c == '`') {
                int end = skipBacktick(rawSql, i);
                out.append(rawSql, i, end);
                i = end;
                continue;
            }
            // 5. 独立数字/十六进制字面量（前一位不是标识符字符）
            if (isNumericLiteralStart(rawSql, i)) {
                i = skipNumber(rawSql, i);
                out.append('?');
                continue;
            }
            out.append(c);
            i++;
        }
        String collapsed = MULTI_SPACE.matcher(out.toString().trim()).replaceAll(" ");
        if (collapsed.isBlank()) {
            return "UNKNOWN_SQL";
        }
        String folded = IN_CLAUSE.matcher(collapsed).replaceAll("IN (?)");
        if (folded.length() <= MAX_NORMALIZED_LENGTH) {
            return folded;
        }
        return folded.substring(0, MAX_NORMALIZED_LENGTH);
    }

    /**
     * 提取归一化 SQL 的首个动词（大写），用于 {@code EVENT("SQL.Method", verb)}。
     */
    public static String extractMethod(String normalizedSql) {
        if (Objects.isNull(normalizedSql) || normalizedSql.isBlank()) {
            return "OTHER";
        }
        String trimmed = normalizedSql.trim();
        int end = 0;
        while (end < trimmed.length() && Character.isLetter(trimmed.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return "OTHER";
        }
        return trimmed.substring(0, end).toUpperCase(Locale.ROOT);
    }

    /**
     * 脱敏 JDBC URL：去除查询参数（可能含密码/token）和 userinfo，仅保留驱动协议、主机端口与库名。
     */
    public static String sanitizeJdbcUrl(String jdbcUrl) {
        if (Objects.isNull(jdbcUrl) || jdbcUrl.isBlank()) {
            return "unknown";
        }
        String cleaned = jdbcUrl.trim();
        int query = cleaned.indexOf('?');
        if (query >= 0) {
            cleaned = cleaned.substring(0, query);
        }
        int semicolon = cleaned.indexOf(';');
        if (semicolon >= 0) {
            cleaned = cleaned.substring(0, semicolon);
        }
        // 若存在 user:pass@host 形态，剥离 @ 之前的凭据部分
        int schemeSep = cleaned.indexOf("://");
        if (schemeSep >= 0) {
            int at = cleaned.indexOf('@', schemeSep + 3);
            int slash = cleaned.indexOf('/', schemeSep + 3);
            if (at >= 0 && (slash < 0 || at < slash)) {
                cleaned = cleaned.substring(0, schemeSep + 3) + cleaned.substring(at + 1);
            }
        }
        return cleaned.length() <= MAX_NORMALIZED_LENGTH
                ? cleaned : cleaned.substring(0, MAX_NORMALIZED_LENGTH);
    }

    private static int skipQuoted(String sql, int start, char quote) {
        int i = start + 1;
        int len = sql.length();
        while (i < len) {
            char c = sql.charAt(i);
            if (c == '\\' && i + 1 < len) {
                i += 2;
                continue;
            }
            if (c == quote) {
                if (i + 1 < len && sql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return len;
    }

    private static int skipBacktick(String sql, int start) {
        int i = start + 1;
        int len = sql.length();
        while (i < len) {
            if (sql.charAt(i) == '`') {
                return i + 1;
            }
            i++;
        }
        return len;
    }

    private static boolean isNumericLiteralStart(String sql, int index) {
        char c = sql.charAt(index);
        if (!Character.isDigit(c)) {
            return false;
        }
        if (index > 0) {
            char prev = sql.charAt(index - 1);
            if (Character.isLetterOrDigit(prev) || prev == '_' || prev == '$') {
                return false;
            }
        }
        return true;
    }

    private static int skipNumber(String sql, int start) {
        int len = sql.length();
        int i = start;
        if (sql.charAt(i) == '0' && i + 1 < len
                && (sql.charAt(i + 1) == 'x' || sql.charAt(i + 1) == 'X')) {
            i += 2;
            while (i < len && isHexDigit(sql.charAt(i))) {
                i++;
            }
            return i;
        }
        while (i < len && (Character.isDigit(sql.charAt(i)) || sql.charAt(i) == '.')) {
            i++;
        }
        if (i < len && (sql.charAt(i) == 'e' || sql.charAt(i) == 'E')) {
            int exp = i + 1;
            if (exp < len && (sql.charAt(exp) == '+' || sql.charAt(exp) == '-')) {
                exp++;
            }
            if (exp < len && Character.isDigit(sql.charAt(exp))) {
                i = exp;
                while (i < len && Character.isDigit(sql.charAt(i))) {
                    i++;
                }
            }
        }
        return i;
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }
}
