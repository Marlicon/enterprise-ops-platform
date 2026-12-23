package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.entity.SalesOrder;
import com.enterpriseops.platform.mapper.SalesOrderMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.UUID;

@Service
public class SalesOrderService {

    private final SalesOrderMapper mapper;
    private final ServiceContractService contractService;
    private final com.enterpriseops.platform.mapper.ProductPackageMapper productMapper;

    public SalesOrderService(SalesOrderMapper mapper, ServiceContractService contractService,
                             com.enterpriseops.platform.mapper.ProductPackageMapper productMapper) {
        this.mapper = mapper;
        this.contractService = contractService;
        this.productMapper = productMapper;
    }


    public PageResult<SalesOrder> find(Long enterpriseId, String status, Long managerId,
                                       int page, int pageSize) {
        int offset = (page - 1) * pageSize;
        return new PageResult<>(mapper.find(enterpriseId, status, managerId, pageSize, offset),
                mapper.count(enterpriseId, status, managerId), page, pageSize);
    }

    /** 游标分页：afterId 为上一页最后一行的主键，第一页传 0。 */
    public java.util.List<SalesOrder> findCursor(Long afterId, int limit) {
        if (afterId == null || afterId < 0 || limit < 1 || limit > 200) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "afterId must be >= 0 and limit must be between 1 and 200");
        }
        return mapper.findCursor(afterId, limit);
    }

    public SalesOrder findById(Long id) {
        SalesOrder order = mapper.findById(id);
        if (order == null) {
            throw new GatewayException(ErrorCode.BUSINESS_RESOURCE_NOT_FOUND,
                    "sales order not found: " + id);
        }
        return order;
    }

    @Transactional
    public SalesOrder approve(Long id) {
        if (contractService == null) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR,
                    "contract service is not configured");
        }
        SalesOrder order = findById(id);
        if (!SalesOrderStatus.canApprove(order.getStatus())) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "only pending orders can be approved");
        }
        int updated = order.getVersion() == null
                ? mapper.updatePendingStatus(id, "APPROVED")
                : mapper.updatePendingStatusCas(id, "APPROVED", order.getVersion());
        if (updated != 1) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "order approval failed because its status changed");
        }
        order.setStatus("APPROVED");
        contractService.createForApprovedOrder(order);
        return order;
    }

    @Transactional
    public SalesOrder create(Long enterpriseId, Long productId, Integer quantity,
                             java.math.BigDecimal totalAmount, Long campaignId, Long managerId) {
        if (quantity == null || quantity <= 0) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED, "quantity must be positive");
        }
        if (totalAmount == null || totalAmount.signum() <= 0) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED, "totalAmount must be positive");
        }
        if (managerId == null) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "managerId must come from the login session");
        }
        if (productMapper == null) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR,
                    "product service is not configured; cannot price order server-side");
        }
        com.enterpriseops.platform.entity.ProductPackage product = productMapper.findById(productId);
        if (product == null) {
            throw new GatewayException(ErrorCode.BUSINESS_RESOURCE_NOT_FOUND,
                    "product package not found: " + productId);
        }
        if (!"ON_SALE".equals(product.getStatus())) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "product is not on sale: " + productId);
        }
        // 金额必须由服务端按产品价格快照重算，绝不信任客户端传入的 totalAmount。
        // 客户端值仅保留在签名中以兼容旧调用方，但只做"提示性核对"，不参与落库。
        if (product.getMonthlyPrice() == null || product.getMonthlyPrice().signum() <= 0) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR,
                    "product has no valid price for server-side pricing");
        }
        java.math.BigDecimal computedAmount = product.getMonthlyPrice()
                .multiply(java.math.BigDecimal.valueOf(quantity));
        SalesOrder order = new SalesOrder();
        order.setOrderNo("SO-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        order.setEnterpriseId(enterpriseId);
        order.setProductId(productId);
        order.setManagerId(managerId);
        order.setCampaignId(campaignId);
        order.setQuantity(quantity);
        order.setTotalAmount(computedAmount);
        order.setStatus("PENDING_APPROVAL");
        if (mapper.insert(order) != 1) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR,
                    "sales order insert did not affect exactly one row");
        }
        return order;
    }

    @Transactional
    public SalesOrder reject(Long id) {
        SalesOrder order = findById(id);
        if (!SalesOrderStatus.canReject(order.getStatus())) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "only pending orders can be rejected");
        }
        int updated = order.getVersion() == null
                ? mapper.updatePendingStatus(id, "REJECTED")
                : mapper.updatePendingStatusCas(id, "REJECTED", order.getVersion());
        if (updated != 1) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "order rejection failed because its status changed");
        }
        order.setStatus("REJECTED");
        return order;
    }
}
