package com.enterpriseops.platform.service;

import com.enterpriseops.platform.entity.SalesOrder;
import com.enterpriseops.platform.mapper.SalesOrderMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;

class SalesOrderServiceTest {

    @Test
    void returnsOrderPage() {
        SalesOrderMapper mapper = mock(SalesOrderMapper.class);
        ServiceContractService contractService = mock(ServiceContractService.class);
        SalesOrder order = new SalesOrder();
        order.setId(1L);
        when(mapper.find(1L, "APPROVED", 2L, 20, 0)).thenReturn(java.util.List.of(order));
        when(mapper.count(1L, "APPROVED", 2L)).thenReturn(1L);

        var result = new SalesOrderService(mapper, contractService, null).find(1L, "APPROVED", 2L, 1, 20);

        assertEquals(1, result.items().size());
        assertEquals(1L, result.total());
    }

    @Test
    void rejectsUnknownOrder() {
        SalesOrderMapper mapper = mock(SalesOrderMapper.class);
        when(mapper.findById(999L)).thenReturn(null);

        assertThrows(GatewayException.class,
                () -> new SalesOrderService(mapper, mock(ServiceContractService.class), null).findById(999L));
    }

    @Test
    void recomputesAmountServerSideIgnoringClientValue() {
        SalesOrderMapper mapper = mock(SalesOrderMapper.class);
        ServiceContractService contractService = mock(ServiceContractService.class);
        com.enterpriseops.platform.mapper.ProductPackageMapper productMapper =
                mock(com.enterpriseops.platform.mapper.ProductPackageMapper.class);
        com.enterpriseops.platform.entity.ProductPackage product =
                new com.enterpriseops.platform.entity.ProductPackage();
        product.setId(10L);
        product.setStatus("ON_SALE");
        product.setMonthlyPrice(new java.math.BigDecimal("99.50"));
        when(productMapper.findById(10L)).thenReturn(product);
        when(mapper.insert(any(SalesOrder.class))).thenReturn(1);

        // 客户端传 1 分钱试图低价下单，服务端应按 99.50 × 3 = 298.50 重算。
        SalesOrder result = new SalesOrderService(mapper, contractService, productMapper)
                .create(1L, 10L, 3, new java.math.BigDecimal("0.01"), null, 2L);

        assertEquals(0, new java.math.BigDecimal("298.50").compareTo(result.getTotalAmount()),
                "金额必须由服务端按产品价格×数量重算，不得信任客户端传入值");
    }

    @Test
    void rejectsCreateWhenProductServiceUnavailable() {
        SalesOrderMapper mapper = mock(SalesOrderMapper.class);
        SalesOrderService service = new SalesOrderService(mapper,
                mock(ServiceContractService.class), null);

        assertThrows(GatewayException.class,
                () -> service.create(1L, 10L, 1, java.math.BigDecimal.ONE, null, 2L));
    }

    @Test
    void approvesPendingOrderAndCreatesContract() {
        SalesOrderMapper mapper = mock(SalesOrderMapper.class);
        ServiceContractService contractService = mock(ServiceContractService.class);
        SalesOrder order = new SalesOrder();
        order.setId(1L);
        order.setStatus("PENDING_APPROVAL");
        order.setEnterpriseId(1L);
        when(mapper.findById(1L)).thenReturn(order);
        when(mapper.updatePendingStatus(1L, "APPROVED")).thenReturn(1);

        SalesOrder result = new SalesOrderService(mapper, contractService, null).approve(1L);

        assertEquals("APPROVED", result.getStatus());
        verify(contractService).createForApprovedOrder(order);
    }
}
