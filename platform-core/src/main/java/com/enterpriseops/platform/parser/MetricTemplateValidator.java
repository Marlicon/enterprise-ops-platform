package com.enterpriseops.platform.parser;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.JsonAggregateFunction;
import net.sf.jsqlparser.expression.JsonFunction;
import net.sf.jsqlparser.expression.MySQLGroupConcat;
import net.sf.jsqlparser.expression.TranscodingFunction;
import net.sf.jsqlparser.expression.TrimFunction;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 指标 sqlTemplate 注册/更新校验器。
 *
 * <p>这是查询链路唯一真正执行的输入（{@code MetricCompiler.compile()} 的产物来自它），
 * 必须fail-closed。设计要点：</p>
 * <ul>
 *   <li>表/列/函数白名单是<b>固定常量</b>，不从被校验 SQL 自身提取——否则攻击者写什么就允许什么；</li>
 *   <li>先补齐占位符做样例渲染再解析，因为模板含 {@code {groupBy}} 等占位符无法直接解析；</li>
 *   <li>结构层禁 UNION / 子查询 / CTE / 危险函数，AST 层检查表、列、聚合函数、LIMIT；</li>
 *   <li>渲染后的 SQL 用于调用方做 EXPLAIN dry-run，但本校验器本身不碰数据库。</li>
 * </ul>
 */
@Component
public class MetricTemplateValidator {

    private static final Set<String> ALLOWED_TABLES = Set.of(
            "enterprise_customer", "user_account", "user_role", "customer_manager_assignment",
            "product_package", "marketing_campaign", "sales_lead", "sales_order",
            "service_contract", "service_ticket", "ticket_satisfaction",
            "agent_metric_daily", "agent_metric_daily_dim");

    private static final Set<String> ALLOWED_COLUMNS = Set.of(
            "id", "enterprise_id", "enterprise_name", "credit_code", "industry", "region",
            "status", "created_at", "updated_at", "username", "display_name",
            "user_id", "role_code", "manager_id", "assigned_at", "product_code", "product_name",
            "description", "billing_cycle", "monthly_price", "target_customer_type",
            "campaign_id", "campaign_name", "campaign_type", "discount_rate", "start_at", "end_at",
            "created_by", "source", "contact_name", "contact_phone", "stage", "next_follow_up_at",
            "order_no", "product_id", "quantity", "total_amount", "ordered_at",
            "contract_no", "order_id", "start_date", "amount",
            "ticket_no", "contract_id", "assignee_id", "category", "priority", "title",
            "sla_deadline", "resolved_at", "ticket_id", "score", "comment",
            "metric_id", "stat_date", "product", "campaign", "value");

    private static final Set<String> ALLOWED_FUNCTIONS = Set.of(
            "count", "sum", "avg", "min", "max");

    private static final List<String> REQUIRED_PLACEHOLDERS = List.of("{timeRange}", "{limit}");
    private static final Set<String> KNOWN_PLACEHOLDERS =
            Set.of("{groupBy}", "{filters}", "{timeRange}", "{limit}");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{[A-Za-z]+\\}");
    private static final Pattern DANGEROUS_FUNCTIONS = Pattern.compile(
            "\\b(load_file|sleep|benchmark|sys_eval|sys_exec|xp_cmdshell|extractvalue|updatexml)\\s*\\(",
            Pattern.CASE_INSENSITIVE);

    public static final String SAMPLE_GROUP_COLUMN = "status";
    public static final String SAMPLE_FILTER = "1 = 1";
    public static final String SAMPLE_TIME_RANGE = "created_at BETWEEN '2020-01-01' AND '2020-01-02'";
    public static final String SAMPLE_LIMIT = "100";

    /**
     * 校验模板，返回样例渲染后的 SQL（供调用方做 EXPLAIN dry-run）。
     * 校验失败一律抛 SQL_POLICY_BLOCKED。
     */
    public String validate(String template) {
        if (template == null || template.isBlank()) {
            throw blocked("sqlTemplate is blank");
        }
        checkPlaceholders(template);
        if (DANGEROUS_FUNCTIONS.matcher(template).find()) {
            throw blocked("dangerous function is not allowed in sqlTemplate");
        }
        if (template.indexOf(';') >= 0) {
            throw blocked("multiple statements are not allowed in sqlTemplate");
        }

        String rendered = render(template);
        final Statement statement;
        try {
            statement = CCJSqlParserUtil.parse(rendered);
        } catch (Exception exception) {
            throw blocked("sqlTemplate cannot be parsed after rendering");
        }
        if (!(statement instanceof Select select)) {
            throw blocked("sqlTemplate must be a SELECT statement");
        }
        if (select.getWithItemsList() != null && !select.getWithItemsList().isEmpty()) {
            throw blocked("CTE (WITH ...) is not allowed in sqlTemplate");
        }
        if (!(select.getSelectBody() instanceof PlainSelect plainSelect)) {
            // SetOperationList 覆盖 UNION / INTERSECT / EXCEPT。
            throw blocked("set operations (UNION/INTERSECT/EXCEPT) are not allowed in sqlTemplate");
        }
        checkNoSubQuery(plainSelect);

        List<String> tables = new TablesNamesFinder().getTableList(statement);
        if (tables.isEmpty()) {
            throw blocked("sqlTemplate must reference at least one table");
        }
        for (String table : tables) {
            if (!ALLOWED_TABLES.contains(table.toLowerCase(Locale.ROOT))) {
                throw blocked("table is outside the fixed allowlist: " + table);
            }
        }

        if (select.getLimit() == null) {
            throw blocked("LIMIT is required in sqlTemplate");
        }

        Collectors collectors = new Collectors();
        FunctionGuard functionGuard = new FunctionGuard();
        collectFromPlainSelect(plainSelect, collectors, functionGuard);
        for (String column : collectors.columns) {
            if (!ALLOWED_COLUMNS.contains(column.toLowerCase(Locale.ROOT))) {
                throw blocked("column is outside the fixed allowlist: " + column);
            }
        }
        if (functionGuard.invalid) {
            throw blocked("function is outside the aggregate allowlist");
        }
        return rendered;
    }

    private void checkPlaceholders(String template) {
        for (String required : REQUIRED_PLACEHOLDERS) {
            if (!template.contains(required)) {
                throw blocked("sqlTemplate must contain " + required);
            }
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        Set<String> found = new LinkedHashSet<>();
        while (matcher.find()) {
            String token = matcher.group();
            if (!KNOWN_PLACEHOLDERS.contains(token)) {
                throw blocked("unknown placeholder in sqlTemplate: " + token);
            }
            found.add(token);
        }
        // 结构体占位符必须成对出现在 SELECT 与 GROUP BY，缺失会导致运行时 SQL 语义错误。
        if (found.contains("{groupBy}")) {
            int count = countOccurrences(template, "{groupBy}");
            if (count < 2) {
                throw blocked("{groupBy} must appear in both SELECT and GROUP BY");
            }
        }
    }

    private int countOccurrences(String text, String token) {
        int count = 0;
        int from = 0;
        while ((from = text.indexOf(token, from)) >= 0) {
            count++;
            from += token.length();
        }
        return count;
    }

    /** 用固定样例值替换占位符，得到可解析、可 EXPLAIN 的 SQL。 */
    public String render(String template) {
        return template
                .replace("{groupBy}", SAMPLE_GROUP_COLUMN)
                .replace("{filters}", SAMPLE_FILTER)
                .replace("{timeRange}", SAMPLE_TIME_RANGE)
                .replace("{limit}", SAMPLE_LIMIT);
    }

    private void checkNoSubQuery(PlainSelect plainSelect) {
        FromItem from = plainSelect.getFromItem();
        if (from instanceof ParenthesedSelect) {
            throw blocked("subquery in FROM is not allowed in sqlTemplate");
        }
        if (plainSelect.getJoins() != null) {
            for (Join join : plainSelect.getJoins()) {
                if (join.getRightItem() instanceof ParenthesedSelect) {
                    throw blocked("subquery in JOIN is not allowed in sqlTemplate");
                }
            }
        }
        SubQueryDetector detector = new SubQueryDetector();
        Expression where = plainSelect.getWhere();
        if (where != null) {
            where.accept(detector);
        }
        for (SelectItem<?> item : plainSelect.getSelectItems()) {
            Expression expression = item.getExpression();
            if (expression != null) {
                expression.accept(detector);
            }
        }
        if (detector.found) {
            throw blocked("subquery is not allowed in sqlTemplate");
        }
    }

    private void collectFromPlainSelect(PlainSelect plainSelect, Collectors collectors,
                                        FunctionGuard functionGuard) {
        for (SelectItem<?> item : plainSelect.getSelectItems()) {
            inspect(item.getExpression(), collectors, functionGuard);
        }
        inspect(plainSelect.getWhere(), collectors, functionGuard);
        GroupByElement groupBy = plainSelect.getGroupBy();
        if (groupBy != null && groupBy.getGroupByExpressions() != null) {
            for (Object item : groupBy.getGroupByExpressions().getExpressions()) {
                if (item instanceof Expression expression) {
                    inspect(expression, collectors, functionGuard);
                }
            }
        }
        inspect(plainSelect.getHaving(), collectors, functionGuard);
    }

    private void inspect(Expression expression, Collectors collectors, FunctionGuard functionGuard) {
        if (expression == null) {
            return;
        }
        expression.accept(collectors);
        expression.accept(functionGuard);
    }

    private GatewayException blocked(String reason) {
        return new GatewayException(ErrorCode.SQL_POLICY_BLOCKED, reason);
    }

    private static class SubQueryDetector extends ExpressionVisitorAdapter {
        private boolean found;

        @Override
        public void visit(ParenthesedSelect parenthesedSelect) {
            found = true;
        }

        @Override
        public void visit(InExpression inExpression) {
            // 4.9 中 IN (SELECT ...) 的右值不会自动派发到 visit(ParenthesedSelect)，需显式检查。
            if (inExpression.getRightExpression() instanceof ParenthesedSelect) {
                found = true;
            }
            super.visit(inExpression);
        }
    }

    /** 4.9 把函数拆成多种 Expression 子类，全部覆盖成"非白名单即拒绝"。 */
    private static class FunctionGuard extends ExpressionVisitorAdapter {
        private boolean invalid;

        private void check(String name) {
            if (name == null || !ALLOWED_FUNCTIONS.contains(name.toLowerCase(Locale.ROOT))) {
                invalid = true;
            }
        }

        @Override
        public void visit(Function function) {
            check(function.getName());
            super.visit(function);
        }

        @Override
        public void visit(MySQLGroupConcat groupConcat) {
            check("group_concat");
        }

        @Override
        public void visit(JsonFunction jsonFunction) {
            check("json_function");
        }

        @Override
        public void visit(JsonAggregateFunction jsonAggregateFunction) {
            check("json_aggregate_function");
        }

        @Override
        public void visit(TranscodingFunction transcodingFunction) {
            check("transcoding_function");
        }

        @Override
        public void visit(TrimFunction trimFunction) {
            check("trim_function");
        }
    }

    private static class Collectors extends ExpressionVisitorAdapter {
        private final List<String> columns = new ArrayList<>();

        @Override
        public void visit(Column column) {
            columns.add(column.getColumnName());
        }
    }
}
