package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.SqlQueryException;
import com.enterpriseops.platform.common.SqlQueryReason;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.AnyComparisonExpression;
import net.sf.jsqlparser.expression.ArrayConstructor;
import net.sf.jsqlparser.expression.ArrayExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.CollateExpression;
import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.ExtractExpression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.IntervalExpression;
import net.sf.jsqlparser.expression.JdbcNamedParameter;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.JsonExpression;
import net.sf.jsqlparser.expression.KeepExpression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.MySQLGroupConcat;
import net.sf.jsqlparser.expression.NextValExpression;
import net.sf.jsqlparser.expression.NumericBind;
import net.sf.jsqlparser.expression.OracleHierarchicalExpression;
import net.sf.jsqlparser.expression.OverlapsCondition;
import net.sf.jsqlparser.expression.RowConstructor;
import net.sf.jsqlparser.expression.RowGetExpression;
import net.sf.jsqlparser.expression.TimeKeyExpression;
import net.sf.jsqlparser.expression.UserVariable;
import net.sf.jsqlparser.expression.AllValue;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseAnd;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseLeftShift;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseOr;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseRightShift;
import net.sf.jsqlparser.expression.operators.arithmetic.BitwiseXor;
import net.sf.jsqlparser.expression.operators.arithmetic.Concat;
import net.sf.jsqlparser.expression.operators.conditional.XorExpression;
import net.sf.jsqlparser.expression.operators.relational.Contains;
import net.sf.jsqlparser.expression.operators.relational.ContainedBy;
import net.sf.jsqlparser.expression.operators.relational.DoubleAnd;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.FullTextSearch;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsBooleanExpression;
import net.sf.jsqlparser.expression.operators.relational.IsDistinctExpression;
import net.sf.jsqlparser.expression.operators.relational.JsonOperator;
import net.sf.jsqlparser.expression.operators.relational.Matches;
import net.sf.jsqlparser.expression.operators.relational.MemberOfExpression;
import net.sf.jsqlparser.expression.operators.relational.RegExpMatchOperator;
import net.sf.jsqlparser.expression.operators.relational.SimilarToExpression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.Distinct;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * M6 受限只读 SQL 校验器（Text2SQL 专用，不是通用 SQL 防火墙）。
 *
 * <p>按《项目二 Text2SQL 只读查询接口边界》§4 的固定子集做 AST 校验：
 * 单条 SELECT（PlainSelect）、FROM/JOIN 只能是白名单基表、列按表逐列白名单、
 * 函数白名单（5 聚合 + 10 标量）、禁止 CTE/UNION/子查询/窗口/注释/多语句/SELECT * 等。
 * 同时把 LIMIT 规范化为“有效上限 + 1”（多取一行用于判断 truncated）。</p>
 */
@Component
public class SqlQueryValidator {

    public static final int MAX_SQL_LENGTH = 8000;
    public static final int DEFAULT_LIMIT = 100;
    public static final int MAX_LIMIT = 200;

    private final SqlQueryWhitelist whitelist;

    public SqlQueryValidator(SqlQueryWhitelist whitelist) {
        this.whitelist = whitelist;
    }

    /**
     * @param rawSql          原始 SQL（允许末尾单个分号）
     * @param requestedLimit  body.limit，调用方已按 1..200（缺省 100）校验
     * @return 校验后的执行 SQL 与元数据（executionSql 里的 LIMIT = resultLimit + 1）
     */
    public ValidatedSql validate(String rawSql, int requestedLimit) {
        if (requestedLimit < 1 || requestedLimit > MAX_LIMIT) {
            throw new SqlQueryException(SqlQueryReason.SQL_LIMIT_INVALID,
                    "limit must be an integer between 1 and " + MAX_LIMIT);
        }
        String sql = rawSql == null ? "" : rawSql.trim();
        if (sql.isEmpty()) {
            throw reject(SqlQueryReason.SQL_EMPTY, "sql is required");
        }
        if (sql.length() > MAX_SQL_LENGTH) {
            throw reject(SqlQueryReason.SQL_TOO_LONG,
                    "sql must not exceed " + MAX_SQL_LENGTH + " characters");
        }
        sql = scanAndStrip(sql);

        final Statement statement;
        try {
            statement = CCJSqlParserUtil.parse(sql);
        } catch (Exception exception) {
            throw reject(SqlQueryReason.SQL_PARSE_ERROR,
                    "SQL cannot be parsed; check the syntax against the V1 SELECT subset");
        }
        if (!(statement instanceof Select select)) {
            throw reject(SqlQueryReason.SQL_NOT_SINGLE_SELECT,
                    "only a single read-only SELECT statement is allowed");
        }
        if (select.getWithItemsList() != null && !select.getWithItemsList().isEmpty()) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "CTE (WITH) is not allowed in V1");
        }
        if (!(select.getSelectBody() instanceof PlainSelect plainSelect)) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                    "UNION / set operations are not allowed in V1; use a single SELECT");
        }
        rejectTopLevelClauses(select, plainSelect);

        FromItem fromItem = plainSelect.getFromItem();
        if (fromItem == null) {
            throw reject(SqlQueryReason.SQL_TABLE_NOT_ALLOWED,
                    "a FROM clause referencing an allowed table is required");
        }
        if (!(fromItem instanceof Table firstTable)) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                    "subqueries / derived tables in FROM are not allowed in V1");
        }

        Map<String, String> qualifierToTable = new LinkedHashMap<>();
        LinkedHashSet<String> tablesUsed = new LinkedHashSet<>();
        registerTable(firstTable, qualifierToTable, tablesUsed);

        List<Join> joins = plainSelect.getJoins();
        if (joins != null) {
            for (Join join : joins) {
                validateJoin(join);
                if (!(join.getFromItem() instanceof Table joinedTable)) {
                    throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                            "subqueries / derived tables in JOIN are not allowed in V1");
                }
                registerTable(joinedTable, qualifierToTable, tablesUsed);
            }
        }

        List<SelectItem<?>> selectItems = plainSelect.getSelectItems();
        if (selectItems == null || selectItems.isEmpty()) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "select list must not be empty");
        }
        LinkedHashSet<String> outputNames = new LinkedHashSet<>();
        List<String> outputColumns = new ArrayList<>();
        Set<String> aliases = new LinkedHashSet<>();
        for (SelectItem<?> item : selectItems) {
            Expression expression = item.getExpression();
            if (expression == null) {
                throw reject(SqlQueryReason.SQL_PARSE_ERROR, "select item is empty");
            }
            if (expression instanceof AllColumns || expression instanceof AllTableColumns) {
                throw reject(SqlQueryReason.SQL_SELECT_STAR_NOT_ALLOWED,
                        "SELECT * / table.* is not allowed; list allowed columns explicitly (COUNT(*) is allowed)");
            }
            new ExpressionValidator(qualifierToTable, tablesUsed, false, Set.of()).validate(expression);
            String name = outputName(item, expression);
            if (name.isBlank() || name.length() > 128) {
                throw reject(SqlQueryReason.SQL_PARSE_ERROR, "select item must have a valid output name");
            }
            if (!outputNames.add(name.toLowerCase(Locale.ROOT))) {
                throw reject(SqlQueryReason.SQL_DUPLICATE_COLUMN,
                        "duplicate output column name '" + name + "'; add distinct aliases");
            }
            outputColumns.add(name);
            aliases.add(name.toLowerCase(Locale.ROOT));
        }

        if (plainSelect.getWhere() != null) {
            new ExpressionValidator(qualifierToTable, tablesUsed, false, aliases).validate(plainSelect.getWhere());
        }
        if (joins != null) {
            for (Join join : joins) {
                for (Expression on : join.getOnExpressions()) {
                    new ExpressionValidator(qualifierToTable, tablesUsed, false, aliases).validate(on);
                }
            }
        }
        GroupByElement groupBy = plainSelect.getGroupBy();
        if (groupBy != null && groupBy.getGroupByExpressionList() != null) {
            if (groupBy.isMysqlWithRollup()
                    || (groupBy.getGroupingSets() != null && !groupBy.getGroupingSets().isEmpty())) {
                throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "GROUP BY WITH ROLLUP / GROUPING SETS are not allowed in V1");
            }
            for (Object item : groupBy.getGroupByExpressionList().getExpressions()) {
                if (!(item instanceof Expression expression)) {
                    throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "unsupported GROUP BY item");
                }
                new ExpressionValidator(qualifierToTable, tablesUsed, true, aliases).validate(expression);
            }
        }
        if (plainSelect.getHaving() != null) {
            new ExpressionValidator(qualifierToTable, tablesUsed, true, aliases).validate(plainSelect.getHaving());
        }
        List<OrderByElement> orderByElements = plainSelect.getOrderByElements();
        if (orderByElements != null) {
            for (OrderByElement orderBy : orderByElements) {
                new ExpressionValidator(qualifierToTable, tablesUsed, true, aliases).validate(orderBy.getExpression());
            }
        }

        Integer sqlLimit = readSqlLimit(plainSelect);
        int effectiveLimit = Math.min(requestedLimit, MAX_LIMIT);
        int resultLimit = sqlLimit == null ? effectiveLimit : Math.min(sqlLimit, effectiveLimit);
        int executionLimit = resultLimit + 1; // 多取一行判断 truncated
        Limit rewritten = new Limit();
        rewritten.setRowCount(new LongValue(executionLimit));
        plainSelect.setLimit(rewritten);

        return new ValidatedSql(statement.toString(), List.copyOf(tablesUsed), List.copyOf(outputColumns),
                resultLimit, sqlLimit, requestedLimit);
    }

    private void rejectTopLevelClauses(Select select, PlainSelect plainSelect) {
        if (select.getOffset() != null || select.getFetch() != null || select.getLimitBy() != null
                || plainSelect.getOffset() != null || plainSelect.getFetch() != null
                || plainSelect.getLimitBy() != null) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "OFFSET / FETCH / LIMIT BY are not allowed in V1");
        }
        if (plainSelect.getIntoTables() != null && !plainSelect.getIntoTables().isEmpty()
                || plainSelect.getIntoTempTable() != null) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SELECT ... INTO is not allowed");
        }
        if (plainSelect.getForMode() != null || plainSelect.getForUpdateTable() != null
                || plainSelect.getWait() != null || plainSelect.isNoWait() || plainSelect.isSkipLocked()) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "locking clauses (FOR UPDATE etc.) are not allowed");
        }
        if (plainSelect.getQualify() != null
                || (plainSelect.getWindowDefinitions() != null && !plainSelect.getWindowDefinitions().isEmpty())) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "window functions / QUALIFY are not allowed in V1");
        }
        if (plainSelect.getOracleHierarchical() != null || plainSelect.getOracleHint() != null
                || plainSelect.getKsqlWindow() != null || plainSelect.getOptimizeFor() != null
                || plainSelect.getTop() != null || plainSelect.getSkip() != null
                || plainSelect.getFirst() != null
                || (plainSelect.getLateralViews() != null && !plainSelect.getLateralViews().isEmpty())
                || plainSelect.getMySqlHintStraightJoin()) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "unsupported SELECT clause in V1");
        }
        Distinct distinct = plainSelect.getDistinct();
        if (distinct != null && distinct.getOnSelectItems() != null && !distinct.getOnSelectItems().isEmpty()) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "DISTINCT ON is not allowed in V1");
        }
    }

    private void validateJoin(Join join) {
        if (join.isNatural() || join.isCross() || join.isRight() || join.isFull() || join.isStraight()
                || join.isSemi() || join.isApply() || join.isWindowJoin()
                || (join.isOuter() && !join.isLeft())) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                    "only INNER JOIN and LEFT JOIN with an explicit ON condition are allowed in V1");
        }
        boolean allowedType = join.isLeft() || join.isInnerJoin() || join.isInner();
        if (!allowedType) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                    "only INNER JOIN and LEFT JOIN with an explicit ON condition are allowed in V1");
        }
        if (join.getUsingColumns() != null && !join.getUsingColumns().isEmpty()) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "JOIN ... USING is not allowed; use an explicit ON condition");
        }
        if (join.getOnExpressions() == null || join.getOnExpressions().isEmpty()) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "JOIN requires an explicit ON condition");
        }
        if (join.getOnExpressions().size() > 1) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "JOIN ON must be a single condition expression");
        }
    }

    private void registerTable(Table table, Map<String, String> qualifierToTable, Set<String> tablesUsed) {
        String schema = table.getSchemaName();
        if (schema != null && !schema.isBlank()) {
            throw reject(SqlQueryReason.SQL_TABLE_NOT_ALLOWED,
                    "schema-qualified / cross-database tables are not allowed");
        }
        String tableName = SqlQueryWhitelist.normalize(table.getName());
        if (!whitelist.isTableAllowed(tableName)) {
            throw reject(SqlQueryReason.SQL_TABLE_NOT_ALLOWED,
                    "table is not in the allowlist: " + safeIdentifier(tableName));
        }
        String alias = table.getAlias() == null ? null : SqlQueryWhitelist.normalize(table.getAlias().getName());
        String qualifier = (alias == null || alias.isBlank()) ? tableName : alias;
        if (qualifierToTable.containsKey(qualifier)) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                    "duplicate table alias / qualifier: " + safeIdentifier(qualifier) + "; alias every table explicitly");
        }
        qualifierToTable.put(qualifier, tableName);
        tablesUsed.add(tableName);
    }

    private String outputName(SelectItem<?> item, Expression expression) {
        if (item.getAlias() != null && item.getAlias().getName() != null && !item.getAlias().getName().isBlank()) {
            return stripIdentifier(item.getAlias().getName()).trim();
        }
        if (expression instanceof Column column) {
            return SqlQueryWhitelist.normalize(column.getColumnName());
        }
        return expression.toString();
    }

    private Integer readSqlLimit(PlainSelect plainSelect) {
        Limit limit = plainSelect.getLimit();
        if (limit == null) {
            return null;
        }
        if (limit.getOffset() != null) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "LIMIT with an offset is not allowed; use LIMIT n");
        }
        if (limit.isLimitAll() || limit.isLimitNull()) {
            throw reject(SqlQueryReason.SQL_LIMIT_INVALID, "LIMIT must be an integer literal between 0 and 200");
        }
        if (!(limit.getRowCount() instanceof LongValue value)) {
            throw reject(SqlQueryReason.SQL_LIMIT_INVALID, "LIMIT must be a non-negative integer literal");
        }
        long raw = value.getValue();
        if (raw < 0 || raw > Integer.MAX_VALUE) {
            throw reject(SqlQueryReason.SQL_LIMIT_INVALID, "LIMIT must be a non-negative integer literal");
        }
        return (int) raw;
    }

    /**
     * 文本级预扫：拒绝注释（--、/* *​/、#）与多语句（末尾单个分号除外）；字符串/反引号内的符号不算。
     * 必须在解析前做：JSqlParser 会剥掉注释，解析后无法知道原文是否含注释绕过。
     */
    private String scanAndStrip(String sql) {
        int semicolon = -1;
        int length = sql.length();
        char quote = 0;
        for (int i = 0; i < length; i++) {
            char c = sql.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote != '`') {
                    i++; // 跳过反斜杠转义的下一个字符
                    continue;
                }
                if (c == quote) {
                    if (i + 1 < length && sql.charAt(i + 1) == quote) {
                        i++; // 双写引号转义
                        continue;
                    }
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
                continue;
            }
            if (c == '#') {
                throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SQL comments (#) are not allowed");
            }
            if (c == '-' && i + 1 < length && sql.charAt(i + 1) == '-') {
                throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SQL comments (--) are not allowed");
            }
            if (c == '/' && i + 1 < length && sql.charAt(i + 1) == '*') {
                throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SQL comments (/* */) are not allowed");
            }
            if (c == ';') {
                if (semicolon >= 0) {
                    throw reject(SqlQueryReason.SQL_NOT_SINGLE_SELECT, "only a single statement is allowed");
                }
                semicolon = i;
            }
        }
        if (quote != 0) {
            throw reject(SqlQueryReason.SQL_PARSE_ERROR, "unterminated quoted literal or identifier");
        }
        if (semicolon >= 0) {
            if (!sql.substring(semicolon + 1).trim().isEmpty()) {
                throw reject(SqlQueryReason.SQL_NOT_SINGLE_SELECT,
                        "only a single statement is allowed; trailing content after ';' is not accepted");
            }
            sql = sql.substring(0, semicolon).trim();
            if (sql.isEmpty()) {
                throw reject(SqlQueryReason.SQL_EMPTY, "sql is required");
            }
        }
        return sql;
    }

    private String stripIdentifier(String identifier) {
        String value = identifier.trim();
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '`' && last == '`') || (first == '"' && last == '"')) {
                value = value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private String safeIdentifier(String identifier) {
        String value = identifier == null ? "" : identifier.replaceAll("[^A-Za-z0-9_$]", "_");
        return value.length() > 64 ? value.substring(0, 64) : value;
    }

    private SqlQueryException reject(SqlQueryReason reason, String detail) {
        return new SqlQueryException(reason, detail);
    }

    /** 单次校验的表达式访问器：逐列解析别名/表白名单、逐函数查白名单、禁子查询/窗口/CAST 等。 */
    private final class ExpressionValidator extends ExpressionVisitorAdapter {

        private final Map<String, String> qualifierToTable;
        private final Set<String> tablesUsed;
        private final boolean allowAliases;
        private final Set<String> selectAliases;

        private ExpressionValidator(Map<String, String> qualifierToTable, Set<String> tablesUsed,
                                    boolean allowAliases, Set<String> selectAliases) {
            this.qualifierToTable = qualifierToTable;
            this.tablesUsed = tablesUsed;
            this.allowAliases = allowAliases;
            this.selectAliases = selectAliases;
        }

        void validate(Expression expression) {
            if (expression == null) {
                throw reject(SqlQueryReason.SQL_PARSE_ERROR, "empty expression is not allowed");
            }
            expression.accept(this);
        }

        @Override
        public void visit(Column column) {
            if (column.getTable() != null) {
                String schema = column.getTable().getSchemaName();
                if (schema != null && !schema.isBlank()) {
                    throw reject(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED,
                            "schema-qualified column references are not allowed");
                }
            }
            String columnName = SqlQueryWhitelist.normalize(column.getColumnName());
            if (columnName.isEmpty()) {
                throw reject(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED, "empty column reference");
            }
            String qualifier = column.getTable() == null ? null
                    : SqlQueryWhitelist.normalize(column.getTable().getName());
            if (qualifier != null && !qualifier.isEmpty()) {
                String table = qualifierToTable.get(qualifier);
                if (table == null) {
                    throw reject(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED,
                            "unknown table qualifier for column: " + safeIdentifier(qualifier)
                                    + "." + safeIdentifier(columnName));
                }
                if (!whitelist.isColumnAllowed(table, columnName)) {
                    throw reject(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED,
                            "column is not in the allowlist: " + table + "." + safeIdentifier(columnName));
                }
                return;
            }
            if (allowAliases && selectAliases.contains(columnName)) {
                return;
            }
            List<String> hits = new ArrayList<>();
            for (String table : tablesUsed) {
                if (whitelist.isColumnAllowed(table, columnName)) {
                    hits.add(table);
                }
            }
            if (hits.isEmpty()) {
                throw reject(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED,
                        "column is not in the allowlist: " + safeIdentifier(columnName));
            }
            if (hits.size() > 1) {
                throw reject(SqlQueryReason.SQL_COLUMN_NOT_ALLOWED,
                        "column is ambiguous; qualify it with a table alias: " + safeIdentifier(columnName));
            }
        }

        @Override
        public void visit(Function function) {
            String name = SqlQueryWhitelist.normalize(function.getName());
            if (name.isEmpty() || name.contains(".")) {
                throw reject(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "function is not in the allowlist");
            }
            String kind = whitelist.functionKind(name);
            if (kind == null) {
                throw reject(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED,
                        "function is not in the allowlist: " + safeIdentifier(name));
            }
            if (function.getKeep() != null || function.getNamedParameters() != null) {
                throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "unsupported function modifier: " + safeIdentifier(name));
            }
            if (function.isAllColumns() && !"count".equals(name)) {
                throw reject(SqlQueryReason.SQL_SELECT_STAR_NOT_ALLOWED,
                        "only COUNT(*) may use '*'; list allowed columns explicitly");
            }
            ExpressionList<?> parameters = function.getParameters();
            if (parameters == null) {
                return;
            }
            for (Expression argument : parameters.getExpressions()) {
                // AllTableColumns extends AllColumns：必须先判子类，否则 COUNT(t.*) 会被误放行。
                if (argument instanceof AllTableColumns) {
                    throw reject(SqlQueryReason.SQL_SELECT_STAR_NOT_ALLOWED,
                            "table.* is not allowed inside functions");
                }
                if (argument instanceof AllColumns) {
                    if ("count".equals(name)) {
                        continue; // COUNT(*) 允许
                    }
                    throw reject(SqlQueryReason.SQL_SELECT_STAR_NOT_ALLOWED,
                            "only COUNT(*) may use '*'; list allowed columns explicitly");
                }
                argument.accept(this);
            }
        }

        @Override
        public void visit(InExpression inExpression) {
            inExpression.getLeftExpression().accept(this);
            Expression right = inExpression.getRightExpression();
            if (right instanceof ParenthesedSelect || right instanceof Select) {
                throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                        "subqueries (IN (SELECT ...)) are not allowed in V1");
            }
            if (right instanceof ExpressionList<?> list) {
                for (Expression item : list.getExpressions()) {
                    item.accept(this);
                }
            } else if (right != null) {
                right.accept(this);
            }
        }

        @Override
        public void visit(ParenthesedSelect select) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "subqueries are not allowed in V1");
        }

        @Override
        public void visit(Select select) {
            // JSqlParser 4.9：ParenthesedSelect（标量子查询）经 Select.accept(ExpressionVisitor) → visit(Select)。
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "subqueries are not allowed in V1");
        }

        @Override
        public void visit(ExistsExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "subqueries (EXISTS) are not allowed in V1");
        }

        @Override
        public void visit(AnyComparisonExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "subqueries (ANY/ALL) are not allowed in V1");
        }

        @Override
        public void visit(AnalyticExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "window functions (OVER) are not allowed in V1");
        }

        @Override
        public void visit(CastExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "CAST is not in the V1 SQL subset");
        }

        @Override
        public void visit(ExtractExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "EXTRACT is not in the V1 SQL subset");
        }

        @Override
        public void visit(IntervalExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "INTERVAL is not in the V1 SQL subset");
        }

        @Override
        public void visit(Concat expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "concatenation operator is not allowed in V1");
        }

        @Override
        public void visit(JsonExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "JSON expressions are not allowed in V1");
        }

        @Override
        public void visit(JsonOperator expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "JSON operators are not allowed in V1");
        }

        @Override
        public void visit(RowConstructor<?> expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "row constructors are not allowed in V1");
        }

        @Override
        public void visit(ArrayExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "array expressions are not allowed in V1");
        }

        @Override
        public void visit(ArrayConstructor expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "array constructors are not allowed in V1");
        }

        @Override
        public void visit(CollateExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "COLLATE is not allowed in V1");
        }

        @Override
        public void visit(MySQLGroupConcat expression) {
            throw reject(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "GROUP_CONCAT is not in the allowlist");
        }

        @Override
        public void visit(NextValExpression expression) {
            throw reject(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED, "sequence functions are not allowed");
        }

        @Override
        public void visit(TimeKeyExpression expression) {
            throw reject(SqlQueryReason.SQL_FUNCTION_NOT_ALLOWED,
                    "non-deterministic/time functions (NOW/CURRENT_DATE etc.) are not allowed; use date literals");
        }

        @Override
        public void visit(DateTimeLiteralExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED,
                    "typed date/time literals are not allowed; use quoted literals like '2026-09-30'");
        }

        @Override
        public void visit(UserVariable expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "user variables are not allowed");
        }

        @Override
        public void visit(NumericBind expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "bind variables are not allowed");
        }

        @Override
        public void visit(JdbcParameter expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "parameter placeholders are not allowed");
        }

        @Override
        public void visit(JdbcNamedParameter expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "parameter placeholders are not allowed");
        }

        @Override
        public void visit(OracleHierarchicalExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "CONNECT BY is not allowed in V1");
        }

        @Override
        public void visit(KeepExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "KEEP is not allowed in V1");
        }

        @Override
        public void visit(AllValue expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "ALL/ANY subquery expressions are not allowed in V1");
        }

        @Override
        public void visit(RowGetExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "row expressions are not allowed in V1");
        }

        @Override
        public void visit(OverlapsCondition expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "OVERLAPS is not allowed in V1");
        }

        @Override
        public void visit(FullTextSearch expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "full-text search is not allowed in V1");
        }

        @Override
        public void visit(RegExpMatchOperator expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "REGEXP is not allowed in V1");
        }

        @Override
        public void visit(Matches expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "full-text MATCH is not allowed in V1");
        }

        @Override
        public void visit(SimilarToExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "SIMILAR TO is not allowed in V1");
        }

        @Override
        public void visit(IsDistinctExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "IS [NOT] DISTINCT FROM is not allowed in V1");
        }

        @Override
        public void visit(IsBooleanExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "IS TRUE/FALSE is not allowed in V1");
        }

        @Override
        public void visit(MemberOfExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "MEMBER OF is not allowed in V1");
        }

        @Override
        public void visit(Contains expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "CONTAINS is not allowed in V1");
        }

        @Override
        public void visit(ContainedBy expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "CONTAINED BY is not allowed in V1");
        }

        @Override
        public void visit(DoubleAnd expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "&& operator is not allowed in V1");
        }

        @Override
        public void visit(XorExpression expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "XOR is not allowed in V1");
        }

        @Override
        public void visit(BitwiseAnd expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "bitwise operators are not allowed in V1");
        }

        @Override
        public void visit(BitwiseOr expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "bitwise operators are not allowed in V1");
        }

        @Override
        public void visit(BitwiseXor expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "bitwise operators are not allowed in V1");
        }

        @Override
        public void visit(BitwiseRightShift expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "bitwise operators are not allowed in V1");
        }

        @Override
        public void visit(BitwiseLeftShift expression) {
            throw reject(SqlQueryReason.SQL_FEATURE_NOT_ALLOWED, "bitwise operators are not allowed in V1");
        }
    }

    /**
     * @param executionSql  服务端实际执行的 SQL（LIMIT 已重写为 resultLimit + 1）
     * @param tables        命中的白名单表（按出现顺序）
     * @param outputColumns 输出列名（已检查重复）
     * @param resultLimit   本次最多返回的行数（= min(body.limit, 200) 与 SQL LIMIT 的较小者）
     * @param sqlLimit      SQL 原自带 LIMIT（没有则为 null）
     * @param requestedLimit 请求体 limit（缺省 100）
     */
    public record ValidatedSql(String executionSql, List<String> tables, List<String> outputColumns,
                               int resultLimit, Integer sqlLimit, int requestedLimit) {
    }
}
