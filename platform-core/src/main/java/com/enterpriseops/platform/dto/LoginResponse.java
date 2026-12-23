package com.enterpriseops.platform.dto;

import java.util.List;

public record LoginResponse(String token, Long userId, String displayName,
                            Long enterpriseId, List<String> roles) {
}
