package com.enterpriseops.platform.security;

import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.service.GatewayException;
import org.springframework.stereotype.Component;

/**
 * 在 SQL 的 WHERE 子句中注入租户条件。
 *
 * <p>注入发生在 SQL AST 上，而不是直接拼接字符串，
 * 这样可以避免把权限条件错误地放到聚合之后。谓词全部用 JSQLParser Expression
 * 对象构造（含子查询），不再用 parseCondExpression 拼接身份值。</p>
 *
 * <p>作用域角色取 {@link TenantContext#scopeRole()}（多角色中最严格者），
 * 动作权限不得复用该值；两者语义分离。</p>
 */
@Component
public class RowLevelPolicyInjector {

    private static final String ASSIGNMENT_TABLE = "customer_manager_assignment";

    public String inject(String sql, String tenantColumn, TenantContext context) {
        if (context == null || context.scopeRole() == null || context.scopeRole().isBlank()) {
            throw new GatewayException(ErrorCode.AUTHENTICATION_FAILED, "tenant context is required");
        }
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            if (!(statement instanceof Select select)
                    || !(select.getSelectBody() instanceof PlainSelect plainSelect)) {
                // UNION / 子查询等形态无法保证谓词注入位置，返回专用错误码而不是借用 ACCESS_DENIED。
                throw new GatewayException(ErrorCode.ROW_POLICY_UNSUPPORTED,
                        "row-level policy supports plain SELECT statements only");
            }

            Expression tenantPredicate = buildScopePredicate(tenantColumn, context);
            if (tenantPredicate == null) {
                return statement.toString();
            }
            if (plainSelect.getWhere() == null) {
                plainSelect.setWhere(tenantPredicate);
            } else {
                plainSelect.setWhere(new AndExpression(plainSelect.getWhere(), tenantPredicate));
            }
            return statement.toString();
        } catch (GatewayException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new GatewayException(ErrorCode.ROW_POLICY_UNSUPPORTED,
                    "unable to inject row-level policy", exception);
        }
    }

    private Expression buildScopePredicate(String tenantColumn, TenantContext context) {
        String scopeRole = context.scopeRole();
        if (Roles.OPS_ADMIN.equals(scopeRole) || Roles.SERVICE_AGENT.equals(scopeRole)) {
            return null;
        }
        if (Roles.CUSTOMER_MANAGER.equals(scopeRole)) {
            if (!isNumeric(context.actorId())) {
                throw new GatewayException(ErrorCode.AUTHENTICATION_FAILED,
                        "customer manager identity is required");
            }
            // tenantColumn IN (SELECT enterprise_id FROM customer_manager_assignment WHERE manager_id = <long>)
            PlainSelect assignmentSelect = new PlainSelect();
            assignmentSelect.setFromItem(new Table(ASSIGNMENT_TABLE));
            assignmentSelect.addSelectItem(new Column("enterprise_id"));
            assignmentSelect.setWhere(new EqualsTo(
                    new Column("manager_id"), new LongValue(Long.parseLong(context.actorId()))));
            ParenthesedSelect subSelect = new ParenthesedSelect();
            subSelect.setSelect(assignmentSelect);
            return new InExpression(new Column(tenantColumn), subSelect);
        }
        if (context.tenantId() == null || context.tenantId().isBlank()) {
            throw new GatewayException(ErrorCode.AUTHENTICATION_FAILED, "tenant context is required");
        }
        // 企业范围：用 StringValue 承载已转义字面量，由 AST 负责正确 quoted 输出。
        return new EqualsTo(new Column(tenantColumn),
                new StringValue(escapeLiteral(context.tenantId())));
    }

    private boolean isNumeric(String value) {
        return value != null && value.matches("\\d+");
    }

    private String escapeLiteral(String value) {
        return value.replace("'", "''");
    }
}
