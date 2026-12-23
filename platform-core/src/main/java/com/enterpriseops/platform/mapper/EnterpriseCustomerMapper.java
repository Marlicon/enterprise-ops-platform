package com.enterpriseops.platform.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import com.enterpriseops.platform.entity.EnterpriseCustomer;

import java.util.List;

@Mapper
public interface EnterpriseCustomerMapper {

    @Select("""
            <script>
            SELECT id, enterprise_name, credit_code, industry, region, status, created_at, updated_at
            FROM enterprise_customer
            <where>
                <if test="region != null and region != ''">region = #{region}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="scopeEnterpriseId != null">AND id = #{scopeEnterpriseId}</if>
                <if test="scopeManagerId != null">AND EXISTS (
                    SELECT 1 FROM customer_manager_assignment a
                    WHERE a.enterprise_id = id AND a.manager_id = #{scopeManagerId})</if>
            </where>
            ORDER BY id
            LIMIT #{pageSize} OFFSET #{offset}
            </script>
            """)
    List<EnterpriseCustomer> find(String region, String status, Long scopeEnterpriseId,
                                  Long scopeManagerId, int pageSize, int offset);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM enterprise_customer
            <where>
                <if test="region != null and region != ''">region = #{region}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
                <if test="scopeEnterpriseId != null">AND id = #{scopeEnterpriseId}</if>
                <if test="scopeManagerId != null">AND EXISTS (
                    SELECT 1 FROM customer_manager_assignment a
                    WHERE a.enterprise_id = id AND a.manager_id = #{scopeManagerId})</if>
            </where>
            </script>
            """)
    long count(String region, String status, Long scopeEnterpriseId, Long scopeManagerId);

    @Select("""
            SELECT id, enterprise_name, credit_code, industry, region, status, created_at, updated_at
            FROM enterprise_customer
            WHERE id = #{id}
            """)
    EnterpriseCustomer findById(Long id);

    @Select("""
            <script>
            SELECT id, enterprise_name, credit_code, industry, region, status, created_at, updated_at
            FROM enterprise_customer
            WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY id
            </script>
            """)
    List<EnterpriseCustomer> findByIds(List<Long> ids);

    @Insert("""
            INSERT INTO enterprise_customer (enterprise_name, credit_code, industry, region, status)
            VALUES (#{enterpriseName}, #{creditCode}, #{industry}, #{region}, #{status})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(EnterpriseCustomer customer);
}
