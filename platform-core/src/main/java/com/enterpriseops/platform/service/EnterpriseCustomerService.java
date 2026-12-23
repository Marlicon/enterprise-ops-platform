package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.entity.EnterpriseCustomer;
import com.enterpriseops.platform.mapper.EnterpriseCustomerMapper;
import com.enterpriseops.platform.security.Roles;
import com.enterpriseops.platform.security.TenantContext;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class EnterpriseCustomerService {

    private final EnterpriseCustomerMapper mapper;

    public EnterpriseCustomerService(EnterpriseCustomerMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 企业列表按调用方数据范围收窄：平台角色全量、客户经理只看分配企业、企业角色只看本企业。
     * 作用域条件在 SQL 层生效，避免先查全量再在内存过滤造成的越权与分页计数错误。
     */
    public PageResult<EnterpriseCustomer> find(String region, String status, int page, int pageSize,
                                               TenantContext context) {
        Long scopeEnterpriseId = null;
        Long scopeManagerId = null;
        String scopeRole = context.scopeRole();
        if (!Roles.OPS_ADMIN.equals(scopeRole) && !Roles.SERVICE_AGENT.equals(scopeRole)) {
            if (Roles.CUSTOMER_MANAGER.equals(scopeRole)) {
                scopeManagerId = Long.valueOf(context.actorId());
            } else {
                scopeEnterpriseId = Long.valueOf(context.tenantId());
            }
        }
        int offset = (page - 1) * pageSize;
        return new PageResult<>(
                mapper.find(region, status, scopeEnterpriseId, scopeManagerId, pageSize, offset),
                mapper.count(region, status, scopeEnterpriseId, scopeManagerId), page, pageSize);
    }

    public EnterpriseCustomer findById(Long id) {
        EnterpriseCustomer customer = mapper.findById(id);
        if (customer == null) {
            throw new GatewayException(ErrorCode.BUSINESS_RESOURCE_NOT_FOUND,
                    "enterprise customer not found: " + id);
        }
        return customer;
    }

    /** 批量按主键取数：一次 SQL 替代逐条查询，配合审计展示层消除 N+1。 */
    public List<EnterpriseCustomer> findByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        if (ids.size() > 100) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "batch size must not exceed 100");
        }
        return mapper.findByIds(ids);
    }

    public EnterpriseCustomer create(String enterpriseName, String creditCode,
                                     String industry, String region) {
        EnterpriseCustomer customer = new EnterpriseCustomer();
        customer.setEnterpriseName(enterpriseName);
        customer.setCreditCode(creditCode);
        customer.setIndustry(industry);
        customer.setRegion(region);
        customer.setStatus("ACTIVE");
        if (mapper.insert(customer) != 1) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR,
                    "enterprise customer insert did not affect exactly one row");
        }
        return customer;
    }
}
