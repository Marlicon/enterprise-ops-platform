package com.enterpriseops.platform.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import com.enterpriseops.platform.entity.ProductPackage;

import java.util.List;

@Mapper
public interface ProductPackageMapper {

    @Select("""
            SELECT id, product_code, product_name, description, billing_cycle, monthly_price,
                   target_customer_type, status, created_at
            FROM product_package
            WHERE (#{status} IS NULL OR status = #{status})
            ORDER BY id
            LIMIT #{pageSize} OFFSET #{offset}
            """)
    List<ProductPackage> find(String status, int pageSize, int offset);

    @Select("""
            SELECT COUNT(*)
            FROM product_package
            WHERE (#{status} IS NULL OR status = #{status})
            """)
    long count(String status);

    @Select("""
            SELECT id, product_code, product_name, description, billing_cycle, monthly_price,
                   target_customer_type, status, created_at
            FROM product_package
            WHERE id = #{id}
            """)
    ProductPackage findById(Long id);

    @Insert("""
            INSERT INTO product_package
                (product_code, product_name, description, billing_cycle, monthly_price,
                 target_customer_type, status)
            VALUES
                (#{productCode}, #{productName}, #{description}, #{billingCycle}, #{monthlyPrice},
                 #{targetCustomerType}, #{status})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ProductPackage product);
}
