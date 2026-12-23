package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.entity.ProductPackage;
import com.enterpriseops.platform.mapper.ProductPackageMapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ProductPackageService {

    private final ProductPackageMapper mapper;

    public ProductPackageService(ProductPackageMapper mapper) {
        this.mapper = mapper;
    }

    public PageResult<ProductPackage> find(String status, int page, int pageSize) {
        int offset = (page - 1) * pageSize;
        return new PageResult<>(mapper.find(status, pageSize, offset),
                mapper.count(status), page, pageSize);
    }

    public ProductPackage findById(Long id) {
        ProductPackage product = mapper.findById(id);
        if (product == null) {
            throw new GatewayException(ErrorCode.BUSINESS_RESOURCE_NOT_FOUND,
                    "product package not found: " + id);
        }
        return product;
    }

    public ProductPackage create(String productCode, String productName, String description,
                                 String billingCycle, java.math.BigDecimal monthlyPrice,
                                 String targetCustomerType) {
        if (!"MONTHLY".equals(billingCycle) && !"YEARLY".equals(billingCycle)) {
            throw new GatewayException(ErrorCode.VALIDATION_FAILED,
                    "billingCycle must be MONTHLY or YEARLY");
        }
        ProductPackage product = new ProductPackage();
        product.setProductCode(productCode);
        product.setProductName(productName);
        product.setDescription(description);
        product.setBillingCycle(billingCycle);
        product.setMonthlyPrice(monthlyPrice);
        product.setTargetCustomerType(targetCustomerType == null || targetCustomerType.isBlank()
                ? "ENTERPRISE" : targetCustomerType);
        product.setStatus("ON_SALE");
        if (mapper.insert(product) != 1) {
            throw new GatewayException(ErrorCode.INTERNAL_ERROR,
                    "product package insert did not affect exactly one row");
        }
        return product;
    }
}
