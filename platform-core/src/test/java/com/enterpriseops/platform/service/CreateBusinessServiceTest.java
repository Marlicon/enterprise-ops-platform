package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.entity.ProductPackage;
import com.enterpriseops.platform.entity.ServiceContract;
import com.enterpriseops.platform.mapper.EnterpriseCustomerMapper;
import com.enterpriseops.platform.mapper.ProductPackageMapper;
import com.enterpriseops.platform.mapper.SalesOrderMapper;
import com.enterpriseops.platform.mapper.ServiceContractMapper;
import com.enterpriseops.platform.mapper.ServiceTicketMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 覆盖 P1 四个创建接口的 Service 层规则：字段落库、后端生成字段、SLA 与合同归属校验。
 */
class CreateBusinessServiceTest {

    @Test
    void createsEnterpriseWithActiveStatus() {
        EnterpriseCustomerMapper mapper = mock(EnterpriseCustomerMapper.class);
        when(mapper.insert(any())).thenReturn(1);

        var customer = new EnterpriseCustomerService(mapper)
                .create("测试企业", "TEST-CREDIT-001", "IT", "华东");

        assertEquals("ACTIVE", customer.getStatus());
        assertEquals("测试企业", customer.getEnterpriseName());
        assertEquals("TEST-CREDIT-001", customer.getCreditCode());
    }

    @Test
    void rejectsEnterpriseInsertFailure() {
        EnterpriseCustomerMapper mapper = mock(EnterpriseCustomerMapper.class);
        when(mapper.insert(any())).thenReturn(0);

        assertThrows(GatewayException.class,
                () -> new EnterpriseCustomerService(mapper).create("A", "B", "C", "D"));
    }

    @Test
    void createsProductAsOnSaleAndDefaultsCustomerType() {
        ProductPackageMapper mapper = mock(ProductPackageMapper.class);
        when(mapper.insert(any())).thenReturn(1);

        var product = new ProductPackageService(mapper)
                .create("PROD-TEST-1", "云主机", "弹性云主机", "MONTHLY",
                        new BigDecimal("199.00"), "ENTERPRISE");

        assertEquals("ON_SALE", product.getStatus());
        assertEquals("MONTHLY", product.getBillingCycle());
    }

    @Test
    void rejectsIllegalBillingCycle() {
        ProductPackageMapper mapper = mock(ProductPackageMapper.class);
        GatewayException ex = assertThrows(GatewayException.class,
                () -> new ProductPackageService(mapper)
                        .create("P", "N", "D", "DAILY", BigDecimal.ONE, "ENTERPRISE"));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
    }

    @Test
    void createsOrderWithServerGeneratedNumberAndPendingStatus() {
        SalesOrderMapper mapper = mock(SalesOrderMapper.class);
        ProductPackageMapper productMapper = mock(ProductPackageMapper.class);
        ProductPackage product = new ProductPackage();
        product.setId(1L);
        product.setStatus("ON_SALE");
        product.setMonthlyPrice(new BigDecimal("199.00"));
        when(productMapper.findById(1L)).thenReturn(product);
        when(mapper.insert(any())).thenReturn(1);

        var order = new SalesOrderService(mapper, mock(ServiceContractService.class), productMapper)
                .create(1L, 1L, 2, new BigDecimal("398.00"), null, 2L);

        assertTrue(order.getOrderNo().startsWith("SO-"));
        assertEquals("PENDING_APPROVAL", order.getStatus());
        assertEquals(2L, order.getManagerId());
        assertEquals(1L, order.getEnterpriseId());
    }

    @Test
    void rejectsOrderWithNonOnSaleProduct() {
        SalesOrderMapper mapper = mock(SalesOrderMapper.class);
        ProductPackageMapper productMapper = mock(ProductPackageMapper.class);
        ProductPackage product = new ProductPackage();
        product.setStatus("OFF_SALE");
        when(productMapper.findById(1L)).thenReturn(product);

        GatewayException ex = assertThrows(GatewayException.class,
                () -> new SalesOrderService(mapper, mock(ServiceContractService.class), productMapper)
                        .create(1L, 1L, 1, BigDecimal.ONE, null, 2L));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.errorCode());
    }

    @Test
    void rejectsOrderWithNonPositiveQuantityOrAmount() {
        SalesOrderService service = new SalesOrderService(
                mock(SalesOrderMapper.class), mock(ServiceContractService.class), null);
        assertEquals(ErrorCode.VALIDATION_FAILED, assertThrows(GatewayException.class,
                () -> service.create(1L, 1L, 0, BigDecimal.ONE, null, 2L)).errorCode());
        assertEquals(ErrorCode.VALIDATION_FAILED, assertThrows(GatewayException.class,
                () -> service.create(1L, 1L, 1, BigDecimal.ZERO, null, 2L)).errorCode());
        assertEquals(ErrorCode.VALIDATION_FAILED, assertThrows(GatewayException.class,
                () -> service.create(1L, 1L, 1, BigDecimal.ONE, null, null)).errorCode());
    }

    @Test
    void createsTicketWithSlaAndOpenStatus() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        when(mapper.insert(any())).thenReturn(1);

        var ticket = new ServiceTicketService(mapper, null)
                .create(1L, null, "云主机访问异常", "无法登录", "CLOUD", "URGENT", 3L);

        assertTrue(ticket.getTicketNo().startsWith("TK-"));
        assertEquals("OPEN", ticket.getStatus());
        assertEquals(3L, ticket.getCreatedBy());
        assertTrue(ticket.getSlaDeadline().isAfter(LocalDateTime.now().plusHours(3)));
        assertTrue(ticket.getSlaDeadline().isBefore(LocalDateTime.now().plusHours(5)));
    }

    @Test
    void rejectsTicketWithUnsupportedPriority() {
        ServiceTicketService service = new ServiceTicketService(mock(ServiceTicketMapper.class), null);
        assertEquals(ErrorCode.VALIDATION_FAILED, assertThrows(GatewayException.class,
                () -> service.create(1L, null, "T", "D", "CLOUD", "CRITICAL", 3L)).errorCode());
    }

    @Test
    void rejectsTicketWhenContractBelongsToAnotherEnterprise() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        ServiceContractMapper contractMapper = mock(ServiceContractMapper.class);
        ServiceContract contract = new ServiceContract();
        contract.setId(7L);
        contract.setEnterpriseId(2L);
        when(contractMapper.findById(7L)).thenReturn(contract);

        GatewayException ex = assertThrows(GatewayException.class,
                () -> new ServiceTicketService(mapper, contractMapper)
                        .create(1L, 7L, "T", "D", "CLOUD", "NORMAL", 3L));
        assertEquals(ErrorCode.ACCESS_DENIED, ex.errorCode());
    }

    @Test
    void acceptsTicketWithMatchingContract() {
        ServiceTicketMapper mapper = mock(ServiceTicketMapper.class);
        ServiceContractMapper contractMapper = mock(ServiceContractMapper.class);
        ServiceContract contract = new ServiceContract();
        contract.setId(7L);
        contract.setEnterpriseId(1L);
        when(contractMapper.findById(7L)).thenReturn(contract);
        when(mapper.insert(any())).thenReturn(1);

        var ticket = new ServiceTicketService(mapper, contractMapper)
                .create(1L, 7L, "T", "D", "CLOUD", "NORMAL", 3L);

        assertEquals(7L, ticket.getContractId());
        assertEquals("OPEN", ticket.getStatus());
        org.mockito.Mockito.verify(mapper).insert(any());
    }
}
