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

import static com.inshot.hx.myhelper.config.SessionAuthInterceptor.SESSION_USER_ID;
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
        var current = new User("current-user-id", "current-user-name");
        current.setPasswordHash(passwordHash);
        users.saveAllAndFlush(List.of(first, second, current, new User("session-legacy", "session-legacy")));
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
        assertEquals(ResultCode.BAD_REQUEST.message(), json.readTree(response.body()).path("message").asText());
        assertThat(output.getAll()).contains("Spring MVC 请求被拒绝：route=/api/users/login, status=400")
                .contains("reason=JSON 解析失败，无法识别的 JSON 标记", "行=1，列=")
                .doesNotContain("LEAK_CHECK_PASSWORD", "session-user-a");
    }

    @Test
    void missingBodyIsDistinguishedFromMalformedJson(CapturedOutput output) throws Exception {
        assertEquals(400, login("", null).statusCode());
        assertThat(output.getAll()).contains("reason=缺少请求体");
    }

    @Test
    void invalidAttachmentLogsFieldAndExpectedTypeWithoutValues(CapturedOutput output) throws Exception {
        var cookie = sessionCookie(login(credentials("session-user-a"), null));
        var response = chatPost("/api/chat/send", """
                {"conversationId":1,"content":"PRIVATE_MESSAGE","fileIds":["INVALID_FILE_ID"]}
                """, cookie, "same-origin", true);

        assertEquals(400, response.statusCode());
        assertThat(output.getAll()).contains("字段=fileIds[0]", "期望类型=UUID")
                .doesNotContain("PRIVATE_MESSAGE", "INVALID_FILE_ID");
    }

    @Test
    void historyLogsMissingAndInvalidParametersWithoutValues(CapturedOutput output) throws Exception {
        var cookie = sessionCookie(login(credentials("session-user-a"), null));
        assertEquals(400, get("/api/messages/history", cookie).statusCode());
        assertEquals(400, get("/api/messages/history?conversationId=PRIVATE_ID", cookie).statusCode());
        assertThat(output.getAll()).contains("reason=缺少请求参数：conversationId",
                        "reason=请求参数类型不匹配：conversationId，期望类型=Long")
                .doesNotContain("PRIVATE_ID");
    }

    @Test
    void meReturnsOnlyTheIdentityFromTheSession() throws Exception {
        var cookie = sessionCookie(login(credentials("current-user-name"), null));
        var response = get("/api/users/me?userId=session-user-b", cookie);

        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
        var body = json.readTree(response.body());
        assertEquals(ResultCode.SUCCESS.code(), body.path("code").asInt());
        var data = body.path("data");
        assertEquals(2, data.size());
        assertEquals("current-user-id", data.path("userId").asText());
        assertEquals("current-user-name", data.path("username").asText());
    }

    @Test
    void meRejectsRequestsWithoutAnActiveSession() throws Exception {
        assertUnauthorizedWithoutNewSession(get("/api/users/me?userId=session-user-a", null));
        var cookie = sessionCookie(login(credentials("session-user-a"), null));
        assertLogoutSuccess(logout(cookie, "same-origin"));
        assertUnauthorizedWithoutNewSession(get("/api/users/me", cookie));
    }

    @Test
    void meRejectsSessionsForAccountsThatNoLongerExist() throws Exception {
        var removedUser = new User("removed-user-id", "removed-user-name");
        removedUser.setPasswordHash(users.findById("session-user-a").orElseThrow().getPasswordHash());
        users.saveAndFlush(removedUser);
        var cookie = sessionCookie(login(credentials("removed-user-name"), null));
        users.deleteById(removedUser.getId());

        assertUnauthorizedWithoutNewSession(get("/api/users/me", cookie));
    }

    @Test
    void chatEndpointsRejectUnauthenticatedRequestsWithoutCreatingASession() throws Exception {
        for (var uri : List.of("/api/conversation/my?userId=session-user-a",
                "/api/messages/history?conversationId=1&userId=session-user-a")) {
            assertUnauthorizedWithoutNewSession(get(uri, null));
        }
        for (var uri : List.of("/api/conversation/new", "/api/conversation/rename",
                "/api/conversation/delete", "/api/chat/send")) {
            assertUnauthorizedWithoutNewSession(
                    chatPost(uri, "{\"userId\":\"session-user-a\"}", null, "same-origin", true));
        }
    }

    @Test
    void chatEndpointsUseTheSessionUserEvenWhenAnOldClientSendsAUserId() throws Exception {
        var firstCookie = sessionCookie(login(credentials("session-user-a"), null));
        var secondCookie = sessionCookie(login(credentials("session-user-b"), null));

        var first = chatPost("/api/conversation/new", "{\"userId\":\"session-user-b\"}",
                firstCookie, "same-origin", true);
        var second = chatPost("/api/conversation/new", null, secondCookie, "same-origin", true);
        assertEquals(201, first.statusCode());
        assertEquals(201, second.statusCode());
        var firstConversation = json.readTree(first.body()).path("data");
        var secondConversation = json.readTree(second.body()).path("data");
        var firstId = firstConversation.path("id").asLong();
        var secondId = secondConversation.path("id").asLong();
        assertEquals("session-user-a", firstConversation.path("userId").asText());
        assertEquals("session-user-b", secondConversation.path("userId").asText());

        var list = get("/api/conversation/my?userId=session-user-b", firstCookie);
        assertEquals(200, list.statusCode());
        var conversations = json.readTree(list.body()).path("data").path("conversations");
        assertEquals(1, conversations.size());
        assertEquals(firstId, conversations.get(0).path("id").asLong());

        var historyPath = "/api/messages/history?conversationId=" + secondId + "&userId=session-user-b";
        assertEquals(403, get(historyPath, firstCookie).statusCode());
        var otherConversation = "\"conversationId\":%d,\"userId\":\"session-user-b\"".formatted(secondId);
        assertEquals(403, chatPost("/api/conversation/rename", "{" + otherConversation + ",\"newName\":\"越权改名\"}",
                firstCookie, "same-origin", true).statusCode());
        assertEquals(403, chatPost("/api/conversation/delete", "{" + otherConversation + "}",
                firstCookie, "same-origin", true).statusCode());
        assertEquals(403, chatPost("/api/chat/send", "{" + otherConversation + ",\"content\":\"越权消息\"}",
                firstCookie, "same-origin", true).statusCode());

        var ownerHistory = get(historyPath, secondCookie);
        assertEquals(200, ownerHistory.statusCode());
        assertEquals(0, json.readTree(ownerHistory.body()).path("data").size());
        var ownerConversations = json.readTree(get("/api/conversation/my", secondCookie).body())
                .path("data").path("conversations");
        assertEquals(1, ownerConversations.size());
        assertEquals(secondConversation.path("title"), ownerConversations.get(0).path("title"));
    }

    @Test
    void chatWritesRequireTheProtectionHeaderAndRejectCrossOriginBrowserRequests() throws Exception {
        var cookie = sessionCookie(login(credentials("current-user-name"), null));
        assertEquals(403, chatPost("/api/conversation/new", null, cookie, "same-origin", false).statusCode());
        for (var fetchSite : List.of("same-site", "cross-site")) {
            assertEquals(403, chatPost("/api/conversation/new", null, cookie, fetchSite, true).statusCode());
        }
        var list = get("/api/conversation/my", cookie);
        assertEquals(200, list.statusCode());
        assertEquals(0, json.readTree(list.body()).path("data").path("conversations").size());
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

    private void assertUnauthorizedWithoutNewSession(HttpResponse<String> response) {
        assertEquals(401, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
        assertEquals(ResultCode.UNAUTHORIZED.code(), json.readTree(response.body()).path("code").asInt());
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

    private HttpResponse<String> chatPost(String path, String body, String cookie, String fetchSite,
                                          boolean protectionHeader) throws Exception {
        var request = request(path, cookie).header("Sec-Fetch-Site", fetchSite);
        if (protectionHeader) request.header("X-Requested-With", "XMLHttpRequest");
        if (body != null) request.header("Content-Type", "application/json");
        request.POST(body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> probe(String cookie) throws Exception {
        return get("/test/login-session", cookie);
    }

    private HttpResponse<String> get(String path, String cookie) throws Exception {
        return client.send(request(path, cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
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
            if (session != null && session.getAttribute(SESSION_USER_ID) instanceof String userId) {
                return ResponseEntity.ok(userId);
            }
            return ResponseEntity.status(401).build();
        }
    }
}
