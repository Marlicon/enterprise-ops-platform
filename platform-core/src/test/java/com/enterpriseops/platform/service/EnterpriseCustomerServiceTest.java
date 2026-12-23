package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.entity.EnterpriseCustomer;
import com.enterpriseops.platform.mapper.EnterpriseCustomerMapper;
import com.enterpriseops.platform.security.TenantContext;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EnterpriseCustomerServiceTest {

    @Test
    void returnsCustomerFromMapper() {
        EnterpriseCustomerMapper mapper = mock(EnterpriseCustomerMapper.class);
        EnterpriseCustomer expected = new EnterpriseCustomer();
        expected.setId(1L);
        expected.setEnterpriseName("星河科技有限公司");
        when(mapper.findById(1L)).thenReturn(expected);

        assertEquals(expected, new EnterpriseCustomerService(mapper).findById(1L));
    }

    @Test
    void rejectsUnknownCustomer() {
        EnterpriseCustomerMapper mapper = mock(EnterpriseCustomerMapper.class);
        when(mapper.findById(999L)).thenReturn(null);

        assertThrows(GatewayException.class,
                () -> new EnterpriseCustomerService(mapper).findById(999L));
    }

    @Test
    void enterpriseRoleListIsScopedToOwnTenant() {
        EnterpriseCustomerMapper mapper = mock(EnterpriseCustomerMapper.class);
        when(mapper.find(null, null, 1L, null, 20, 0)).thenReturn(List.of());
        when(mapper.count(null, null, 1L, null)).thenReturn(0L);

        PageResult<EnterpriseCustomer> result = new EnterpriseCustomerService(mapper)
                .find(null, null, 1, 20, new TenantContext("1", "ENTERPRISE_ADMIN", "3"));

        assertEquals(0, result.total());
        verify(mapper).find(null, null, 1L, null, 20, 0);
    }

    @Test
    void customerManagerListIsScopedToAssignments() {
        EnterpriseCustomerMapper mapper = mock(EnterpriseCustomerMapper.class);
        when(mapper.find(null, null, null, 2L, 20, 0)).thenReturn(List.of());
        when(mapper.count(null, null, null, 2L)).thenReturn(0L);

        new EnterpriseCustomerService(mapper).find(null, null, 1, 20,
                new TenantContext("platform", "CUSTOMER_MANAGER", "2"));

        verify(mapper).count(null, null, null, 2L);
    }

    @Test
    void platformAdminListStaysUnscoped() {
        EnterpriseCustomerMapper mapper = mock(EnterpriseCustomerMapper.class);
        when(mapper.find(null, null, null, null, 20, 0)).thenReturn(List.of());
        when(mapper.count(null, null, null, null)).thenReturn(0L);

        new EnterpriseCustomerService(mapper).find(null, null, 1, 20,
                new TenantContext("platform", "OPS_ADMIN", "1"));

        verify(mapper).find(null, null, null, null, 20, 0);
    }
}
