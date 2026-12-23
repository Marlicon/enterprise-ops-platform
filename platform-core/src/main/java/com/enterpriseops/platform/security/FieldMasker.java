package com.enterpriseops.platform.security;

import org.springframework.stereotype.Component;

/**
 * 对返回结果中的敏感字段做最小化脱敏。
 */
@Component
public class FieldMasker {

    public String mask(String value) {
        if (value == null || value.length() <= 4) {
            return "****";
        }
        return value.substring(0, 2) + "****" + value.substring(value.length() - 2);
    }
}
