package com.inshot.hx.myhelper.config;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;

public final class SessionAuthInterceptor implements HandlerInterceptor {

    public static final String SESSION_USER_ID = "userId";
    public static final String AUTHENTICATED_USER_ID = "myhelper.authenticatedUserId";

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod)) return true;

        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var userId = requireUserId(request);
        if (!SAFE_METHODS.contains(request.getMethod())) {
            // 普通跨站表单无法附加这个头；不要为受保护路由放开跨源凭据和该请求头。
            var fetchSite = request.getHeader("Sec-Fetch-Site");
            if (!"XMLHttpRequest".equals(request.getHeader("X-Requested-With"))
                    || (fetchSite != null && !"same-origin".equals(fetchSite))) {
                throw new BusinessException(ResultCode.FORBIDDEN, "不允许跨来源写入或缺少请求保护头");
            }
        }
        request.setAttribute(AUTHENTICATED_USER_ID, userId);
        return true;
    }

    private static String requireUserId(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) {
            try {
                if (session.getAttribute(SESSION_USER_ID) instanceof String userId && !userId.isBlank()) {
                    return userId;
                }
            } catch (IllegalStateException ignored) {
                // 读取时 Session 可能已经被另一个请求作废。
            }
        }
        throw new BusinessException(ResultCode.UNAUTHORIZED);
    }
}
