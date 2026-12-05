package tsh.d94.app.server.interfaces.controller.oauth;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;
import tsh.d94.app.server.apService.oauth.OAuthException;
import tsh.d94.app.server.apService.oauth.OAuthServerService;
import tsh.d94.app.server.apService.oauth.OAuthServerService.TokenResponse;

/**
 * 외부 AI 서버가 직접 부르는 공개 OAuth 엔드포인트 (OAuthSecurityConfig 가 permitAll).
 * 외부 경로 /oauth/*, /.well-known/oauth-authorization-server 는 AP-01 Caddy 가 /tsh/... 로 rewrite 해서 들어온다.
 * 응답은 ApiResponse 가 아니라 RFC 형식 그대로.
 */
@RestController
@RequiredArgsConstructor
public class OAuthServerController {

	private final OAuthServerService service;

	@Value("${application.oauth.issuer:https://api.tongsung.site}")
	private String issuer;

	@Value("${application.oauth.authorize-url:https://service.tongsung.site/oauth/authorize}")
	private String authorizeUrl;

	/** RFC 8414 */
	@GetMapping("/.well-known/oauth-authorization-server")
	public Map<String, Object> metadata() {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("issuer", issuer);
		m.put("authorization_endpoint", authorizeUrl);
		m.put("token_endpoint", issuer + "/oauth/token");
		m.put("registration_endpoint", issuer + "/oauth/register");
		m.put("revocation_endpoint", issuer + "/oauth/revoke");
		m.put("response_types_supported", new String[] {"code"});
		m.put("grant_types_supported", new String[] {"authorization_code", "refresh_token"});
		m.put("code_challenge_methods_supported", new String[] {"S256"});
		m.put("token_endpoint_auth_methods_supported", new String[] {"none", "client_secret_post"});
		m.put("scopes_supported", OAuthServerService.SUPPORTED_SCOPES);
		return m;
	}

	/** RFC 7591 */
	@PostMapping(value = "/oauth/register", consumes = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<Map<String, Object>> register(@RequestBody Map<String, Object> body) {
		return ResponseEntity.status(HttpStatus.CREATED).body(service.register(body));
	}

	@PostMapping(value = "/oauth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
	public ResponseEntity<Map<String, Object>> token(@RequestParam Map<String, String> form) {
		TokenResponse t = service.token(form);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("access_token", t.accessToken());
		body.put("token_type", "Bearer");
		body.put("expires_in", t.expiresIn());
		if (t.refreshToken() != null) {
			body.put("refresh_token", t.refreshToken());
		}
		body.put("scope", t.scope());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
	}

	/** RFC 7009: 모르는 토큰이어도 200 */
	@PostMapping(value = "/oauth/revoke", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
	public ResponseEntity<Void> revoke(@RequestParam(required = false) String token) {
		service.revokeToken(token);
		return ResponseEntity.ok().build();
	}

	@ExceptionHandler(OAuthException.class)
	public ResponseEntity<Map<String, String>> error(OAuthException e) {
		return ResponseEntity.status(e.getStatus()).cacheControl(CacheControl.noStore())
			.body(Map.of("error", e.getError(), "error_description", e.getMessage()));
	}
}
