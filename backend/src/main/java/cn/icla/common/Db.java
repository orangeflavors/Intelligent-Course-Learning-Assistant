package cn.icla.common;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small JDBC helper. Rows are returned as insertion-ordered maps with lower_snake_case keys,
 * independent of the H2/MySQL column-label casing.
 */
@Component
public class Db {
    private final JdbcTemplate jdbc;

    public Db(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    public List<Map<String, Object>> list(String sql, Object... args) {
        return jdbc.query(sql, rowMapper(), args);
    }

    public Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = list(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public <T> T scalar(String sql, Class<T> type, Object... args) {
        try {
            return jdbc.queryForObject(sql, type, args);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    public long count(String sql, Object... args) {
        Number n = scalar(sql, Number.class, args);
        return n == null ? 0L : n.longValue();
    }

    public int update(String sql, Object... args) {
        return jdbc.update(sql, args);
    }

    public int insert(String sql, Object... args) {
        return jdbc.update(sql, args);
    }

    public static RowMapper<Map<String, Object>> rowMapper() {
        return (rs, rowNum) -> {
            ResultSetMetaData md = rs.getMetaData();
            int n = md.getColumnCount();
            Map<String, Object> row = new LinkedHashMap<>(n * 2);
            for (int i = 1; i <= n; i++) {
                String label = md.getColumnLabel(i);
                if (label == null) label = md.getColumnName(i);
                Object value = rs.getObject(i);
                if (value instanceof java.sql.Clob clob) {
                    try {
                        value = clob.getSubString(1, (int) Math.min(clob.length(), Integer.MAX_VALUE));
                    } catch (Exception ignored) {
                        value = null;
                    }
                } else if (value instanceof BigDecimal bd) {
                    value = bd.longValue();
                } else if (value instanceof java.sql.Timestamp ts) {
                    value = ts.toInstant().toString();
                }
                row.put(label.toLowerCase(), value);
            }
            return row;
        };
    }

    public static String str(Map<String, Object> row, String key) {
        if (row == null) return null;
        Object v = row.get(key);
        return v == null ? null : String.valueOf(v);
    }

    public static int integer(Map<String, Object> row, String key, int def) {
        if (row == null) return def;
        Object v = row.get(key);
        if (v instanceof Number n) return n.intValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v instanceof String s && !s.isBlank()) {
            try { return Integer.parseInt(s); } catch (NumberFormatException ignored) { return def; }
        }
        return def;
    }

    public static long longVal(Map<String, Object> row, String key) {
        if (row == null) return 0L;
        Object v = row.get(key);
        if (v instanceof Number n) return n.longValue();
        if (v instanceof String s) {
            try { return Long.parseLong(s); } catch (NumberFormatException ignored) { return 0L; }
        }
        return 0L;
    }

    public static boolean bool(Map<String, Object> row, String key) {
        return integer(row, key, 0) != 0;
    }

    public static List<String> inClause(int n) {
        List<String> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) out.add("?");
        return out;
    }
}
