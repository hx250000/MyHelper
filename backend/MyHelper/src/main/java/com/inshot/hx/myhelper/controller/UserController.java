package com.inshot.hx.myhelper.controller;

import com.inshot.hx.myhelper.common.api.ApiResponse;
import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.common.exception.BusinessException;
import com.inshot.hx.myhelper.dto.request.LoginRequest;
import com.inshot.hx.myhelper.dto.request.RegisterRequest;
import com.inshot.hx.myhelper.dto.response.CurrentUserResponse;
import com.inshot.hx.myhelper.dto.response.LoginResponse;
import com.inshot.hx.myhelper.dto.response.RegisterResponse;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.service.UserService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.inshot.hx.myhelper.config.SessionAuthInterceptor.SESSION_USER_ID;

@RestController
@RequestMapping("/api/users")
@Slf4j
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @PostMapping(value = "/register", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<RegisterResponse> register(@RequestBody RegisterRequest request) {
        return ApiResponse.success(userService.register(request));
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<LoginResponse>> login(@RequestBody LoginRequest loginRequest,
                                                             HttpServletRequest request) {
        var user = userService.login(loginRequest);

        // 验证成功后才建立会话；不沿用登录前或另一个账号的会话。
        var previousSession = request.getSession(false);
        if (previousSession != null) {
            previousSession.invalidate();
        }
        request.getSession(true).setAttribute(SESSION_USER_ID, user.userId());
        log.info("用户登录成功：userId={}, replacedSession={}", user.userId(), previousSession != null);

        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(user));
    }

    @GetMapping(value = "/me", produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<CurrentUserResponse> me(
            @SessionAttribute(name = SESSION_USER_ID, required = false) String userId,
            HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        if (userId == null || userId.isBlank()) {
            throw new BusinessException(ResultCode.UNAUTHORIZED);
        }
        return ApiResponse.success(userService.getCurrentUser(userId));
    }

    @PostMapping(value = "/logout", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> logout(HttpServletRequest request, HttpServletResponse response) {
        // 同站点的其他来源也不能通过浏览器代用户退出。
        var fetchSite = request.getHeader("Sec-Fetch-Site");
        if ("cross-site".equals(fetchSite) || "same-site".equals(fetchSite)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "不允许跨来源退出登录");
        }

        String loggedOutUserId = null;
        var session = request.getSession(false);
        if (session != null) {
            try {
                var principal = session.getAttribute(SESSION_USER_ID);
                session.invalidate();
                if (principal instanceof String userId) {
                    loggedOutUserId = userId;
                }
            } catch (IllegalStateException ignored) {
                // 另一个请求已使 Session 失效，退出仍视为成功。
            }
        }
        response.addCookie(expiredSessionCookie(request));
        if (loggedOutUserId != null) {
            log.info("用户退出登录：userId={}", loggedOutUserId);
        } else {
            log.debug("退出请求没有有效的登录会话");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success());
    }

    private static Cookie expiredSessionCookie(HttpServletRequest request) {
        var config = request.getServletContext().getSessionCookieConfig();
        var cookie = new Cookie(config.getName() == null ? "JSESSIONID" : config.getName(), "");
        var path = config.getPath();
        if (path == null || path.isEmpty()) {
            path = request.getContextPath().isEmpty() ? "/" : request.getContextPath();
        }
        cookie.setPath(path);
        if (config.getDomain() != null) {
            cookie.setDomain(config.getDomain());
        }
        cookie.setHttpOnly(config.isHttpOnly());
        cookie.setSecure(config.isSecure() || request.isSecure());
        cookie.setMaxAge(0);
        return cookie;
    }

    @GetMapping("/all")
    public ApiResponse<List<User>> getAllUser(){
        return ApiResponse.success(userService.getAllUser());
    }
}
