package com.enterpriseops.platform.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 为每个请求建立可追踪的关联 ID。
 *
 * <p>客户端可以传入自己的 X-Request-Id 关联网关调用链；
 * 未传入时由服务端生成。finally 中清理 MDC，避免线程池复用导致串号。</p>
 */
@Component
public class RequestIdFilter extends OncePerRequestFilter {

    public static final String HEADER_NAME = "X-Request-Id";
    public static final String TRACE_MDC_KEY = "traceId";
    private static final String MDC_KEY = "requestId";
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    public static String currentRequestId() {
        return MDC.get(MDC_KEY);
    }

    /** 非法字符的 requestId 一律由服务端重新生成，避免进入日志 / 缓存 key 造成注入或串号。 */
    public static String sanitize(String requestId) {
        return requestId != null && SAFE_REQUEST_ID.matcher(requestId).matches()
                ? requestId : UUID.randomUUID().toString();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String requestId = sanitize(request.getHeader(HEADER_NAME));
        MDC.put(MDC_KEY, requestId);
        // 当前链路不引入全量 OTel：traceId 与 requestId 取同一值，
        // 日志、错误响应、跨服务 Feign 头三处即可串联。
        MDC.put(TRACE_MDC_KEY, requestId);
        response.setHeader(HEADER_NAME, requestId);
        response.setHeader("X-Trace-Id", requestId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(TRACE_MDC_KEY);
            MDC.remove(MDC_KEY);
        }
    }
}
