package com.enterpriseops.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * sql-query 白名单（冻结快照）：由数据侧 data_dictionary.json 的
 * {@code text2sql_allowed_tables} / 列 {@code text2sql_allowed} / {@code text2sql_allowed_functions}
 * 生成（见 tools/gen_sqlquery_whitelist.py 与 src/main/resources/sql-query/whitelist.json）。
 *
 * <p>白名单是接口的权威判定依据：表、列、函数均按小写规范化后比较；未登记一律拒绝。
 * 数据字典升级后必须重新生成并评审，不能运行时从客户端/请求读取。</p>
 */
@Component
public class SqlQueryWhitelist {

    private final String dictionaryVersion;
    private final String datasetVersion;
    private final String dataAsOf;
    private final Map<String, Set<String>> tables;
    private final Set<String> aggregateFunctions;
    private final Set<String> scalarFunctions;
    private final Map<String, List<String>> excludedColumns;

    public SqlQueryWhitelist() {
        this(SqlQueryWhitelist.class.getClassLoader().getResourceAsStream("sql-query/whitelist.json"));
    }

    public SqlQueryWhitelist(InputStream input) {
        if (input == null) {
            throw new IllegalStateException("sql-query whitelist resource is missing: sql-query/whitelist.json");
        }
        try (InputStream stream = input) {
            JsonNode root = new ObjectMapper().readTree(stream);
            this.dictionaryVersion = root.path("dictionaryVersion").asText();
            this.datasetVersion = root.path("datasetVersion").asText();
            this.dataAsOf = root.path("dataAsOf").asText();
            Map<String, Set<String>> tableMap = new LinkedHashMap<>();
            JsonNode tablesNode = root.path("tables");
            tablesNode.fields().forEachRemaining(entry -> {
                Set<String> columns = new LinkedHashSet<>();
                entry.getValue().forEach(node -> columns.add(normalize(node.asText())));
                tableMap.put(normalize(entry.getKey()), Collections.unmodifiableSet(columns));
            });
            this.tables = Collections.unmodifiableMap(tableMap);
            this.aggregateFunctions = readFunctions(root.path("aggregateFunctions"));
            this.scalarFunctions = readFunctions(root.path("scalarFunctions"));
            Map<String, List<String>> excluded = new LinkedHashMap<>();
            root.path("excludedColumns").fields().forEachRemaining(entry -> {
                List<String> cols = new java.util.ArrayList<>();
                entry.getValue().forEach(node -> cols.add(normalize(node.asText())));
                excluded.put(normalize(entry.getKey()), List.copyOf(cols));
            });
            this.excludedColumns = Collections.unmodifiableMap(excluded);
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("sql-query whitelist resource is unreadable", exception);
        }
    }

    private static Set<String> readFunctions(JsonNode node) {
        Set<String> functions = new LinkedHashSet<>();
        node.forEach(item -> functions.add(normalize(item.asText())));
        return Collections.unmodifiableSet(functions);
    }

    public static String normalize(String identifier) {
        if (identifier == null) {
            return "";
        }
        String value = identifier.trim();
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '`' && last == '`') || (first == '"' && last == '"')) {
                value = value.substring(1, value.length() - 1);
            }
        }
        return value.toLowerCase(Locale.ROOT);
    }

    public boolean isTableAllowed(String table) {
        return tables.containsKey(normalize(table));
    }

    public Set<String> columnsOf(String table) {
        return tables.getOrDefault(normalize(table), Set.of());
    }

    public boolean isColumnAllowed(String table, String column) {
        return columnsOf(table).contains(normalize(column));
    }

    /** 返回函数类别："aggregate" / "scalar" / null（不允许）。 */
    public String functionKind(String functionName) {
        String normalized = normalize(functionName);
        if (aggregateFunctions.contains(normalized)) {
            return "aggregate";
        }
        if (scalarFunctions.contains(normalized)) {
            return "scalar";
        }
        return null;
    }

    public boolean isFunctionAllowed(String functionName) {
        return functionKind(functionName) != null;
    }

    public Set<String> allTables() {
        return tables.keySet();
    }

    public Set<String> aggregateFunctions() {
        return aggregateFunctions;
    }

    public Set<String> scalarFunctions() {
        return scalarFunctions;
    }

    public Map<String, List<String>> excludedColumns() {
        return excludedColumns;
    }

    public String dictionaryVersion() {
        return dictionaryVersion;
    }

    public String datasetVersion() {
        return datasetVersion;
    }

    public String dataAsOf() {
        return dataAsOf;
    }
}
