package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.entity.ServiceContract;
import com.enterpriseops.platform.mapper.ServiceContractMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.UUID;

@Service
public class ServiceContractService {

    private final ServiceContractMapper mapper;

    public ServiceContractService(ServiceContractMapper mapper) {
        this.mapper = mapper;
    }

    public PageResult<ServiceContract> find(Long enterpriseId, String status, Long orderId,
                                            int page, int pageSize) {
        int offset = (page - 1) * pageSize;
        return new PageResult<>(mapper.find(enterpriseId, status, orderId, pageSize, offset),
                mapper.count(enterpriseId, status, orderId), page, pageSize);
    }

    public ServiceContract findById(Long id) {
        ServiceContract contract = mapper.findById(id);
        if (contract == null) {
            throw new GatewayException(ErrorCode.BUSINESS_RESOURCE_NOT_FOUND,
                    "service contract not found: " + id);
        }
        return contract;
    }

    public ServiceContract findByContractNo(String contractNo) {
        if (contractNo == null || contractNo.isBlank()) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "contractNo must not be blank");
        }
        ServiceContract contract = mapper.findByContractNo(contractNo);
        if (contract == null) {
            throw new GatewayException(ErrorCode.BUSINESS_RESOURCE_NOT_FOUND,
                    "service contract not found: " + contractNo);
        }
        return contract;
    }

    public ServiceContract createForApprovedOrder(com.enterpriseops.platform.entity.SalesOrder order) {
        ServiceContract contract = new ServiceContract();
        contract.setContractNo("CT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        contract.setOrderId(order.getId());
        contract.setEnterpriseId(order.getEnterpriseId());
        contract.setStartDate(LocalDate.now());
        contract.setEndDate(LocalDate.now().plusYears(1).minusDays(1));
        contract.setAmount(order.getTotalAmount());
        contract.setStatus("ACTIVE");
        mapper.insert(contract);
        return contract;
    }
}
