package com.enterpriseops.platform.service;

import com.enterpriseops.platform.entity.ServiceContract;
import com.enterpriseops.platform.mapper.ServiceContractMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ServiceContractServiceTest {

    @Test
    void returnsContractPage() {
        ServiceContractMapper mapper = mock(ServiceContractMapper.class);
        ServiceContract contract = new ServiceContract();
        contract.setId(1L);
        when(mapper.find(1L, "ACTIVE", null, 20, 0)).thenReturn(java.util.List.of(contract));
        when(mapper.count(1L, "ACTIVE", null)).thenReturn(1L);

        var result = new ServiceContractService(mapper).find(1L, "ACTIVE", null, 1, 20);

        assertEquals(1, result.items().size());
        assertEquals(1L, result.total());
    }

    @Test
    void rejectsUnknownContract() {
        ServiceContractMapper mapper = mock(ServiceContractMapper.class);
        when(mapper.findById(999L)).thenReturn(null);

        assertThrows(GatewayException.class,
                () -> new ServiceContractService(mapper).findById(999L));
    }

    @Test
    void findsContractByBusinessNumber() {
        ServiceContractMapper mapper = mock(ServiceContractMapper.class);
        ServiceContract contract = new ServiceContract();
        contract.setId(1L);
        contract.setContractNo("CT-00001");
        when(mapper.findByContractNo("CT-00001")).thenReturn(contract);

        assertEquals("CT-00001", new ServiceContractService(mapper)
                .findByContractNo("CT-00001").getContractNo());
    }
}
