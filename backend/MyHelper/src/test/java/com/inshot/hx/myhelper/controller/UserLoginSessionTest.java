package com.inshot.hx.myhelper.controller;

import com.inshot.hx.myhelper.common.api.ResultCode;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "spring.config.import=",
        "spring.datasource.url=jdbc:h2:mem:user-login-session;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.model.embedding=none",
        "myhelper.knowledge.enabled=false",
        "spring.ai.openai.api-key=test-key",
        "spring.ai.openai.base-url=http://localhost:9999/v1/",
        "spring.ai.openai.chat.model=test-model"
})
@Import(UserLoginSessionTest.SessionProbe.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class UserLoginSessionTest {

    @LocalServerPort
    private int port;

    @Autowired
    private UserRepository users;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JsonMapper json;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeAll
    void createTestUsers() {
        var passwordHash = passwordEncoder.encode("test-password123");
        var first = new User("session-user-a", "session-user-a");
        first.setPasswordHash(passwordHash);
        var second = new User("session-user-b", "session-user-b");
        second.setPasswordHash(passwordHash);
        users.saveAllAndFlush(List.of(first, second, new User("session-legacy", "session-legacy")));
    }

    @Test
    void successfulLoginReturnsCookieAndBindsUserOnServer(CapturedOutput output) throws Exception {
        var response = login(credentials("session-user-a"), null);
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        var data = json.readTree(response.body()).path("data");
        assertEquals(2, data.size());
        assertEquals("session-user-a", data.path("userId").asText());
        assertEquals("session-user-a", data.path("username").asText());

        var cookieHeader = response.headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(cookieHeader.startsWith("JSESSIONID="));
        assertTrue(cookieHeader.contains("; HttpOnly"));
        assertTrue(cookieHeader.contains("; SameSite=Lax"));
        assertEquals("session-user-a", probe(sessionCookie(response)).body());
        assertEquals(401, probe(null).statusCode());
        assertThat(output.getAll()).contains("用户登录成功：userId=session-user-a, replacedSession=false")
                .doesNotContain("test-password123", sessionCookie(response).substring("JSESSIONID=".length()));
    }

    @Test
    void rejectedLoginDoesNotCreateSession(CapturedOutput output) throws Exception {
        for (var body : List.of("{}", credentials("session-legacy"),
                """
                {"username":"session-user-a","password":"wrong-password"}
                """)) {
            var response = login(body, null);
            assertEquals(401, response.statusCode());
            assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
        }
        assertThat(output.getAll()).contains("业务请求失败：route=/api/users/login, code=40100, status=401")
                .doesNotContain("wrong-password", "test-password123", "session-legacy");
    }

    @Test
    void malformedLoginIsLoggedWithoutTheSubmittedBody(CapturedOutput output) throws Exception {
        var response = login("""
                {"username":"session-user-a","password":LEAK_CHECK_PASSWORD}
                """, null);
        assertEquals(400, response.statusCode());
        assertThat(output.getAll()).contains("Spring MVC 请求被拒绝：route=/api/users/login, status=400")
                .doesNotContain("LEAK_CHECK_PASSWORD");
    }

    @Test
    void reloginReplacesTheOldSession(CapturedOutput output) throws Exception {
        var firstCookie = sessionCookie(login(credentials("session-user-a"), null));
        var second = login(credentials("session-user-b"), firstCookie);
        assertEquals(200, second.statusCode());
        var secondCookie = sessionCookie(second);
        assertNotEquals(firstCookie, secondCookie);
        assertEquals(401, probe(firstCookie).statusCode());
        assertEquals("session-user-b", probe(secondCookie).body());
        assertThat(output.getAll()).contains("用户登录成功：userId=session-user-b, replacedSession=true");
    }

    @Test
    void logoutInvalidatesOnlyTheCurrentSessionAndExpiresItsCookie(CapturedOutput output) throws Exception {
        var login = login(credentials("session-user-a"), null);
        var cookie = sessionCookie(login);
        var otherCookie = sessionCookie(login(credentials("session-user-a"), null));
        assertEquals(200, probe(cookie).statusCode());

        var response = logout(cookie, "same-origin");
        assertLogoutSuccess(response);
        assertEquals(401, probe(cookie).statusCode());
        assertEquals("session-user-a", probe(otherCookie).body());
        assertThat(output.getAll()).contains("用户退出登录：userId=session-user-a")
                .doesNotContain(cookie.substring("JSESSIONID=".length()));
    }

    @Test
    void repeatedAndAnonymousLogoutDoNotCreateSessions() throws Exception {
        var cookie = sessionCookie(login(credentials("session-user-a"), null));
        assertLogoutSuccess(logout(cookie, null));
        assertLogoutSuccess(logout(cookie, null));
        assertLogoutSuccess(logout(null, null));
        assertEquals(401, probe(cookie).statusCode());
    }

    @Test
    void logoutRejectsCrossOriginBrowserRequests(CapturedOutput output) throws Exception {
        var cookie = sessionCookie(login(credentials("session-user-a"), null));
        for (var fetchSite : List.of("same-site", "cross-site")) {
            var response = logout(cookie, fetchSite);
            assertEquals(403, response.statusCode());
            assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
            assertEquals("session-user-a", probe(cookie).body());
        }
        assertThat(output.getAll()).contains("业务请求失败：route=/api/users/logout, code=40300, status=403")
                .doesNotContain("用户退出登录", cookie.substring("JSESSIONID=".length()));
    }

    private void assertLogoutSuccess(HttpResponse<String> response) {
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        var body = json.readTree(response.body());
        assertEquals(ResultCode.SUCCESS.code(), body.path("code").asInt());
        assertTrue(body.path("data").isNull());

        var cookies = response.headers().allValues("Set-Cookie");
        assertEquals(1, cookies.size());
        var cookie = cookies.getFirst();
        assertTrue(cookie.startsWith("JSESSIONID=;"));
        assertTrue(HttpCookie.parse(cookie).getFirst().hasExpired());
        assertTrue(cookie.contains("; Path=/"));
        assertTrue(cookie.contains("; HttpOnly"));
    }

    private HttpResponse<String> login(String body, String cookie) throws Exception {
        var request = request("/api/users/login", cookie).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> logout(String cookie, String fetchSite) throws Exception {
        var request = request("/api/users/logout", cookie).POST(HttpRequest.BodyPublishers.noBody());
        if (fetchSite != null) {
            request.header("Sec-Fetch-Site", fetchSite);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> probe(String cookie) throws Exception {
        return client.send(request("/test/login-session", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path, String cookie) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        return cookie == null ? request : request.header("Cookie", cookie);
    }

    private static String credentials(String username) {
        return """
                {"username":"%s","password":"test-password123"}
                """.formatted(username);
    }

    private static String sessionCookie(HttpResponse<?> response) {
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
    }

    // 仅本测试注册，用于验证容器能用 Cookie 取回服务端身份，不改变正式接口。
    @TestComponent
    @RestController
    static class SessionProbe {
        @GetMapping("/test/login-session")
        ResponseEntity<String> probe(HttpServletRequest request) {
            var session = request.getSession(false);
            if (session != null && session.getAttribute(UserController.SESSION_USER_ID) instanceof String userId) {
                return ResponseEntity.ok(userId);
            }
            return ResponseEntity.status(401).build();
        }
    }
}
