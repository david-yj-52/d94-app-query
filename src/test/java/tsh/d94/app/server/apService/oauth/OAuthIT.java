package tsh.d94.app.server.apService.oauth;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import tsh.d94.app.server.apService.cira.dto.ProjectResponse;
import tsh.d94.app.server.support.CiraFixtures;
import tsh.d94.app.server.support.IntegrationTest;
import tsh.d94.app.server.support.TestContexts;
import tsh.d94.lib.core.apService.auth.RefreshTokenService;

/** 외부 AI OAuth 2.1 (DCR → 동의 → PKCE 교환 → 스코프 강제 → 회전·폐기) 와 소셜 로그인 분기를 실제 보안 체인으로 확인 */
@IntegrationTest
@AutoConfigureMockMvc
class OAuthIT {

	static final String SECRET = "test-only-bridge-secret";
	static final String REDIRECT = "https://claude.ai/api/mcp/auth_callback";
	static final String VERIFIER = "verifier-0123456789-0123456789-0123456789-abcdef";

	@Autowired MockMvc mvc;
	@Autowired OAuthServerService oauth;
	@Autowired CiraFixtures fixtures;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper om;
	@MockitoBean RefreshTokenService refreshTokens; // 테스트에 Redis 가 없다
	@MockitoBean GoogleIdTokenService googleIdTokens; // Google 서명 검증은 GoogleIdTokenServiceTest

	@AfterEach
	void clear() {
		TestContexts.clear();
	}

	// ------------------------------------------------------------------ OAuth 2.1

	@Test
	void fullFlowEnforcesScopesRotatesAndRevokes() throws Exception {
		String email = CiraFixtures.uniqueEmail("oa");
		TestContexts.login(email);
		fixtures.user(email);
		ProjectResponse p = fixtures.project("SCRUM");
		TestContexts.clear();

		mvc.perform(get("/.well-known/oauth-authorization-server")).andExpect(status().isOk())
			.andExpect(jsonPath("$.code_challenge_methods_supported[0]").value("S256"));

		// DCR: 토큰 없이 호출 가능, http://evil 같은 redirect 는 거절
		mvc.perform(post("/oauth/register").contentType(MediaType.APPLICATION_JSON)
			.content("{\"client_name\":\"x\",\"redirect_uris\":[\"http://evil.example/cb\"]}"))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_redirect_uri"));
		JsonNode reg = json(mvc.perform(post("/oauth/register").contentType(MediaType.APPLICATION_JSON)
			.content("{\"client_name\":\"Claude\",\"redirect_uris\":[\"" + REDIRECT + "\"]}"))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
		String clientId = reg.get("client_id").asText();

		// 동의(사용자 JWT 경로는 서비스 직접 호출) → code
		String redirect = oauth.authorize(email, clientId, REDIRECT, "cira:read offline_access", challenge(VERIFIER),
			"S256", "st-1");
		Map<String, String> q = UriComponentsBuilder.fromUriString(redirect).build().getQueryParams().toSingleValueMap();
		assertThat(q.get("state")).isEqualTo("st-1");
		String code = q.get("code");

		// 잘못된 verifier → invalid_grant, 그리고 코드는 1회용이라 이후 올바른 verifier 도 실패해야 하지만
		// 먼저 올바르게 교환한다
		JsonNode tok = json(mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.param("grant_type", "authorization_code").param("code", code).param("client_id", clientId)
				.param("redirect_uri", REDIRECT).param("code_verifier", VERIFIER))
			.andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
			.andReturn().getResponse().getContentAsString());
		String access = tok.get("access_token").asText();
		String refresh = tok.get("refresh_token").asText();
		assertThat(access).startsWith("d94_");

		// 코드 재사용 거절
		mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.param("grant_type", "authorization_code").param("code", code).param("client_id", clientId)
				.param("redirect_uri", REDIRECT).param("code_verifier", VERIFIER))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_grant"));

		// 스코프: cira:read → CIRA 조회 OK, 쓰기 403, DOCS·토큰 관리·OAuth 관리 403
		bearer(get("/api/v1/projects/" + p.getId()), access).andExpect(status().isOk());
		bearer(post("/api/v1/projects/" + p.getId() + "/issues").contentType(MediaType.APPLICATION_JSON).content("{}"),
			access).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("API_TOKEN_READ_ONLY"));
		bearer(get("/api/v1/docs/notes"), access).andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("API_TOKEN_SCOPE"));
		bearer(get("/api/v1/api-tokens"), access).andExpect(status().isForbidden());
		bearer(get("/api/v1/oauth/tokens"), access).andExpect(status().isForbidden());

		// OAuth 토큰은 수동 API 토큰 목록에 안 보이고, 연결된 앱에는 보인다
		assertThat(oauth.connections(email)).hasSize(1);

		// 회전: 새 토큰 발급, 옛 access 는 폐기
		JsonNode tok2 = json(mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.param("grant_type", "refresh_token").param("refresh_token", refresh).param("client_id", clientId))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		String access2 = tok2.get("access_token").asText();
		bearer(get("/api/v1/projects/" + p.getId()), access).andExpect(status().isUnauthorized());
		bearer(get("/api/v1/projects/" + p.getId()), access2).andExpect(status().isOk());

		// 옛 refresh 재사용 = 유출 의심 → 계보 전체 폐기
		mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.param("grant_type", "refresh_token").param("refresh_token", refresh).param("client_id", clientId))
			.andExpect(status().isBadRequest());
		bearer(get("/api/v1/projects/" + p.getId()), access2).andExpect(status().isUnauthorized());
		assertThat(oauth.connections(email)).isEmpty();
	}

	@Test
	void wrongVerifierAndRedirectAreRejectedAndRevokeWorks() throws Exception {
		String email = CiraFixtures.uniqueEmail("ob");
		TestContexts.login(email);
		fixtures.user(email);
		TestContexts.clear();
		String clientId = (String)oauth.register(Map.of("redirect_uris", java.util.List.of(REDIRECT))).get("client_id");

		assertThatThrownBy(() -> oauth.authorize(email, clientId, "https://other.example/cb", null, challenge(VERIFIER),
			"S256", null)).isInstanceOf(OAuthException.class);
		assertThatThrownBy(() -> oauth.authorize(email, clientId, REDIRECT, "admin:all", challenge(VERIFIER), "S256",
			null)).isInstanceOf(OAuthException.class);

		String code = codeOf(oauth.authorize(email, clientId, REDIRECT, "docs:write", challenge(VERIFIER), "S256", null));
		mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.param("grant_type", "authorization_code").param("code", code).param("client_id", clientId)
				.param("redirect_uri", REDIRECT).param("code_verifier", VERIFIER + "x"))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_grant"));

		code = codeOf(oauth.authorize(email, clientId, REDIRECT, "docs:write", challenge(VERIFIER), "S256", null));
		JsonNode tok = json(mvc.perform(post("/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.param("grant_type", "authorization_code").param("code", code).param("client_id", clientId)
				.param("redirect_uri", REDIRECT).param("code_verifier", VERIFIER))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		assertThat(tok.has("refresh_token")).isFalse(); // offline_access 없으면 refresh 없음
		String access = tok.get("access_token").asText();

		mvc.perform(post("/oauth/revoke").contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token", access))
			.andExpect(status().isOk());
		bearer(get("/api/v1/docs/notes"), access).andExpect(status().isUnauthorized());
		mvc.perform(post("/oauth/revoke").contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token", "nope"))
			.andExpect(status().isOk());
	}

	// ------------------------------------------------------------------ 소셜 로그인

	@Test
	void socialLoginBranches() throws Exception {
		// 서명 없음·위조 → 401
		mvc.perform(post("/api/v1/auth/oauth/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isUnauthorized());
		String forged = profile("GOOGLE", "g-1", "a@test.d94", true);
		mvc.perform(post("/api/v1/auth/oauth/login").contentType(MediaType.APPLICATION_JSON).content(forged)
				.header("X-OAuth-Bridge-Timestamp", now()).header("X-OAuth-Bridge-Signature", "00"))
			.andExpect(status().isUnauthorized());

		// Case 3: 신규 가입 (미확인 이메일은 거절)
		String newEmail = CiraFixtures.uniqueEmail("soc");
		bridge("/api/v1/auth/oauth/login", profile("GITHUB", "gh-" + newEmail, newEmail, false))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
		bridge("/api/v1/auth/oauth/login", profile("GITHUB", "gh-" + newEmail, newEmail, true))
			.andExpect(status().isOk()).andExpect(jsonPath("$.data.accessToken").isNotEmpty());
		assertThat(jdbc.queryForObject("SELECT PWD_HASH FROM GS_USER WHERE EMAIL=?", String.class, newEmail)).isNull();
		// Case 1: 이미 연계 → 로그인
		bridge("/api/v1/auth/oauth/login", profile("GITHUB", "gh-" + newEmail, newEmail, true))
			.andExpect(status().isOk());
		// 소셜 전용 계정은 마지막 수단 해제 불가 (서비스 직접)
		assertThatThrownBy(() -> social.removeLink(newEmail, "GITHUB")).isInstanceOf(OAuthException.class)
			.hasFieldOrPropertyWithValue("error", "LAST_LOGIN_METHOD");

		// Case 2: 비밀번호 계정과 같은 이메일 → 409 + linkToken → 비밀번호 확인 후 연계
		String pwEmail = CiraFixtures.uniqueEmail("pw");
		fixtures.user(pwEmail);
		jdbc.update("UPDATE GS_USER SET PWD_HASH=? WHERE EMAIL=?", encoder.encode("passw0rd1"), pwEmail);
		JsonNode conflict = json(bridge("/api/v1/auth/oauth/login", profile("GOOGLE", "g-" + pwEmail, pwEmail, true))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OAUTH_LINK_REQUIRED"))
			.andReturn().getResponse().getContentAsString());
		String linkToken = conflict.at("/data/linkToken").asText();
		mvc.perform(post("/api/v1/auth/oauth/link-confirm").contentType(MediaType.APPLICATION_JSON)
				.content("{\"linkToken\":\"" + linkToken + "\",\"password\":\"wrong1234\"}"))
			.andExpect(status().isUnauthorized());
		mvc.perform(post("/api/v1/auth/oauth/link-confirm").contentType(MediaType.APPLICATION_JSON)
				.content("{\"linkToken\":\"" + linkToken + "x\",\"password\":\"passw0rd1\"}"))
			.andExpect(status().isBadRequest());
		mvc.perform(post("/api/v1/auth/oauth/link-confirm").contentType(MediaType.APPLICATION_JSON)
				.content("{\"linkToken\":\"" + linkToken + "\",\"password\":\"passw0rd1\"}"))
			.andExpect(status().isOk()).andExpect(jsonPath("$.data.accessToken").isNotEmpty());
		bridge("/api/v1/auth/oauth/login", profile("GOOGLE", "g-" + pwEmail, pwEmail, true)).andExpect(status().isOk());

		// 다른 사용자에게 연결된 소셜 계정은 추가 연계 불가
		SocialAuthService.Profile taken = new SocialAuthService.Profile("GOOGLE", "g-" + pwEmail, pwEmail, true, null, null);
		assertThatThrownBy(() -> social.addLink(newEmail, taken)).isInstanceOf(OAuthException.class)
			.hasFieldOrPropertyWithValue("error", "OAUTH_ALREADY_LINKED_TO_OTHER");

		// 비밀번호 설정 후에는 소셜 해제 가능
		social.setPassword(newEmail, "newpass123");
		assertThat(social.removeLink(newEmail, "GITHUB").links()).isEmpty();
	}

	@Test
	void mobileGoogleIdTokenUsesSameSocialLogin() throws Exception {
		String email = CiraFixtures.uniqueEmail("gm");
		org.mockito.Mockito.when(googleIdTokens.verify("good"))
			.thenReturn(new SocialAuthService.Profile("GOOGLE", "g-" + email, email, true, "Mobile", null));
		org.mockito.Mockito.when(googleIdTokens.verify("bad"))
			.thenThrow(new OAuthException(401, "OAUTH_GOOGLE_INVALID", "x"));

		// 브리지 서명 없이도 통과 (permitAll + ID 토큰 검증), 모바일은 본문 refreshToken 을 저장한다
		mvc.perform(post("/api/v1/auth/oauth/google").contentType(MediaType.APPLICATION_JSON).content("{\"idToken\":\"good\"}"))
			.andExpect(status().isOk()).andExpect(jsonPath("$.data.accessToken").isNotEmpty())
			.andExpect(jsonPath("$.data.refreshToken").isNotEmpty());
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM GS_USER WHERE EMAIL=?", Integer.class, email)).isEqualTo(1);
		mvc.perform(post("/api/v1/auth/oauth/google").contentType(MediaType.APPLICATION_JSON).content("{\"idToken\":\"bad\"}"))
			.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("OAUTH_GOOGLE_INVALID"));
	}

	@Autowired SocialAuthService social;
	@Autowired org.springframework.security.crypto.password.PasswordEncoder encoder;

	// ------------------------------------------------------------------ helpers

	private org.springframework.test.web.servlet.ResultActions bearer(
		org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b, String token) throws Exception {
		TestContexts.clear();
		return mvc.perform(b.header("Authorization", "Bearer " + token));
	}

	private org.springframework.test.web.servlet.ResultActions bridge(String url, String body) throws Exception {
		String ts = now();
		return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body)
			.header("X-OAuth-Bridge-Timestamp", ts).header("X-OAuth-Bridge-Signature", hmac("bridge:" + ts + "." + body)));
	}

	private static String profile(String provider, String id, String email, boolean verified) {
		return "{\"provider\":\"" + provider + "\",\"providerUserId\":\"" + id + "\",\"email\":\"" + email
			+ "\",\"emailVerified\":" + verified + ",\"name\":\"Tester\"}";
	}

	private static String now() {
		return String.valueOf(Instant.now().getEpochSecond());
	}

	private static String hmac(String data) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
	}

	private static String challenge(String verifier) throws Exception {
		return Base64.getUrlEncoder().withoutPadding()
			.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
	}

	private static String codeOf(String redirect) {
		return UriComponentsBuilder.fromUriString(redirect).build().getQueryParams().getFirst("code");
	}

	private JsonNode json(String s) throws Exception {
		return om.readTree(s);
	}
}
