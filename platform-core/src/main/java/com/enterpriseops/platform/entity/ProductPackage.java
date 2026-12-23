package com.enterpriseops.platform.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 可销售的运营商产品或套餐。
 */
public class ProductPackage {

    private Long id;
    private String productCode;
    private String productName;
    private String description;
    private String billingCycle;
    private BigDecimal monthlyPrice;
    private String targetCustomerType;
    private String status;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getProductCode() { return productCode; }
    public void setProductCode(String productCode) { this.productCode = productCode; }
    public String getProductName() { return productName; }
    public void setProductName(String productName) { this.productName = productName; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getBillingCycle() { return billingCycle; }
    public void setBillingCycle(String billingCycle) { this.billingCycle = billingCycle; }
    public BigDecimal getMonthlyPrice() { return monthlyPrice; }
    public void setMonthlyPrice(BigDecimal monthlyPrice) { this.monthlyPrice = monthlyPrice; }
    public String getTargetCustomerType() { return targetCustomerType; }
    public void setTargetCustomerType(String targetCustomerType) { this.targetCustomerType = targetCustomerType; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
