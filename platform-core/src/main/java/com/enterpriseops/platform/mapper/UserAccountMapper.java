package com.enterpriseops.platform.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Delete;
import com.enterpriseops.platform.entity.UserAccount;

import java.util.List;

@Mapper
public interface UserAccountMapper {

    @Select("""
            SELECT id, enterprise_id, username, display_name, password_hash, status
            FROM user_account
            WHERE username = #{username}
            """)
    UserAccount findByUsername(String username);

    @Select("""
            SELECT id, enterprise_id, username, display_name, password_hash, status
            FROM user_account
            WHERE id = #{id}
            """)
    UserAccount findById(Long id);

    @Select("""
            <script>
            SELECT id, enterprise_id, username, display_name, status
            FROM user_account
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
            </where>
            ORDER BY id
            LIMIT #{pageSize} OFFSET #{offset}
            </script>
            """)
    List<UserAccount> find(Long enterpriseId, String status, int pageSize, int offset);

    @Select("""
            <script>
            SELECT COUNT(*) FROM user_account
            <where>
                <if test="enterpriseId != null">enterprise_id = #{enterpriseId}</if>
                <if test="status != null and status != ''">AND status = #{status}</if>
            </where>
            </script>
            """)
    long count(Long enterpriseId, String status);

    @Select("""
            SELECT role_code
            FROM user_role
            WHERE user_id = #{userId}
            ORDER BY role_code
            """)
    List<String> findRoles(Long userId);

    @Update("""
            UPDATE user_account SET status = #{status} WHERE id = #{id}
            """)
    int updateStatus(Long id, String status);

    @Insert("""
            INSERT INTO user_role (user_id, role_code) VALUES (#{userId}, #{roleCode})
            """)
    int insertRole(Long userId, String roleCode);

    @Delete("""
            DELETE FROM user_role WHERE user_id = #{userId}
            """)
    int deleteRoles(Long userId);
}
