package com.enterpriseops.platform.controller;

import jakarta.validation.Valid;
import com.enterpriseops.platform.common.Result;
import com.enterpriseops.platform.dto.LoginRequest;
import com.enterpriseops.platform.dto.LoginResponse;
import com.enterpriseops.platform.service.AuthService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService service;

    public AuthController(AuthService service) {
        this.service = service;
    }

    @PostMapping("/login")
    public Result<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return Result.success(UUID.randomUUID().toString(), service.login(request),
                null, null, Instant.now());
    }
}
