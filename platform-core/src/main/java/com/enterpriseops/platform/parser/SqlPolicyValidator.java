package com.enterpriseops.platform.parser;

import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.util.TablesNamesFinder;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class SqlPolicyValidator {

    private static final Pattern DANGEROUS_FUNCTIONS =
            Pattern.compile("\\b(load_file|sleep|benchmark|sys_eval|sys_exec|xp_cmdshell)\\s*\\(",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern WRITE_OPERATION =
            Pattern.compile("^\\s*(insert|update|delete|replace|truncate|drop|alter|create|grant|revoke)\\b",
                    Pattern.CASE_INSENSITIVE);

    public ValidatedSql validate(String candidateSql, Set<String> allowedTables, Set<String> allowedColumns) {
        // 先做廉价的文本级拦截，再交给 JSqlParser 做结构化 AST 解析。
        if (candidateSql == null || candidateSql.isBlank()) {
            throw blocked("candidate SQL is blank");
        }
        if (candidateSql.indexOf(';') >= 0) {
            throw blocked("multiple statements are not allowed");
        }
        if (WRITE_OPERATION.matcher(candidateSql).find()) {
            throw blocked("write operation is not allowed");
        }
        if (DANGEROUS_FUNCTIONS.matcher(candidateSql).find()) {
            throw blocked("dangerous function is not allowed");
        }
        final Statement statement;
        try {
            statement = CCJSqlParserUtil.parse(candidateSql);
        } catch (Exception exception) {
            // 解析失败不能当作安全 SQL；无法理解的语句必须拒绝执行。
            throw blocked("SQL cannot be parsed");
        }
        if (!(statement instanceof Select select)
                || !(select.getSelectBody() instanceof PlainSelect plainSelect)) {
            throw blocked("only plain SELECT statements are allowed");
        }
        // LIMIT 判定基于 AST，而不是对 statement.toString() 做正则匹配。
        // 正则可被注释 / 子查询内的 LIMIT 绕过；AST 只认顶层 PlainSelect 的真实 LIMIT。
        if (select.getLimit() == null) {
            throw blocked("LIMIT is required");
        }
        // 从 AST 提取真实表名，避免用字符串 contains 导致 evil_sales_order 伪装成 sales_order。
        List<String> referencedTables = new TablesNamesFinder().getTableList(statement);
        Set<String> normalizedAllowedTables = allowedTables.stream()
                .map(table -> table.toLowerCase(Locale.ROOT))
                .collect(java.util.stream.Collectors.toSet());
        boolean allTablesAllowed = referencedTables.stream()
                .map(table -> table.toLowerCase(Locale.ROOT))
                .allMatch(normalizedAllowedTables::contains);
        if (!allTablesAllowed || referencedTables.isEmpty()) {
            throw blocked("table is outside the allowlist");
        }

        // 列白名单：提供非空白名单时逐列校验，空集合表示调用方有意不约束列（如意图校验路径）。
        if (allowedColumns != null && !allowedColumns.isEmpty()) {
            Set<String> normalizedAllowedColumns = allowedColumns.stream()
                    .map(column -> column.toLowerCase(Locale.ROOT))
                    .collect(java.util.stream.Collectors.toSet());
            ColumnCollector collector = new ColumnCollector();
            for (SelectItem<?> item : plainSelect.getSelectItems()) {
                if (item.getExpression() != null) {
                    item.getExpression().accept(collector);
                }
            }
            Expression where = plainSelect.getWhere();
            if (where != null) {
                where.accept(collector);
            }
            GroupByElement groupBy = plainSelect.getGroupBy();
            if (groupBy != null && groupBy.getGroupByExpressions() != null) {
                for (Object item : groupBy.getGroupByExpressions().getExpressions()) {
                    if (item instanceof Expression expression) {
                        expression.accept(collector);
                    }
                }
            }
            for (String column : collector.columns) {
                if (!normalizedAllowedColumns.contains(column.toLowerCase(Locale.ROOT))) {
                    throw blocked("column is outside the allowlist: " + column);
                }
            }
        }
        return new ValidatedSql(statement, statement.toString().toLowerCase(Locale.ROOT));
    }

    public Set<String> extractTables(String sql) {
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            return new TablesNamesFinder().getTableList(statement).stream()
                    .map(table -> table.toLowerCase(Locale.ROOT))
                    .collect(java.util.stream.Collectors.toSet());
        } catch (Exception exception) {
            throw new GatewayException(ErrorCode.SQL_POLICY_BLOCKED,
                    "baseline SQL cannot be parsed", exception);
        }
    }

    private GatewayException blocked(String reason) {
        return new GatewayException(ErrorCode.SQL_POLICY_BLOCKED, reason);
    }

    private static class ColumnCollector extends ExpressionVisitorAdapter {
        private final List<String> columns = new ArrayList<>();

        @Override
        public void visit(Column column) {
            columns.add(column.getColumnName());
        }

        @Override
        public void visit(Function function) {
            // 函数入参里的列也要纳入校验，不能因为包在聚合函数里就跳过。
            super.visit(function);
        }
    }

    public record ValidatedSql(Statement statement, String normalizedSql) {
    }
}
