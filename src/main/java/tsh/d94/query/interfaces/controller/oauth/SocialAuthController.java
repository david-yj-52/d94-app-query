package tsh.d94.app.server.interfaces.controller.oauth;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;
import tsh.d94.app.server.apService.oauth.GoogleIdTokenService;
import tsh.d94.app.server.apService.oauth.OAuthException;
import tsh.d94.app.server.apService.oauth.SocialAuthService;
import tsh.d94.app.server.apService.oauth.SocialAuthService.Links;
import tsh.d94.lib.core.apService.auth.dto.LoginResponse;
import tsh.d94.lib.core.interfaces.rest.ApiResponse;

/**
 * 소셜 로그인 · 계정 연계.
 * /api/v1/auth/oauth/** 는 lib-core permitAll — 대신 브리지 HMAC(login)·Google ID 토큰 서명(google) 또는 linkToken+비밀번호(link-confirm)로 보호.
 * /api/v1/account/** 는 JWT 로그인 필요 (API 토큰 범위 밖).
 */
@RestController
@RequiredArgsConstructor
public class SocialAuthController {

	static final String TS = "X-OAuth-Bridge-Timestamp";
	static final String SIG = "X-OAuth-Bridge-Signature";

	private final SocialAuthService service;
	private final GoogleIdTokenService google;

	public record GoogleLoginRequest(String idToken) {
	}

	/** 본문 {enc} 는 EncryptedCredentialBodyAdvice 가 풀어 준다 (purpose=login) */
	public record LinkConfirmRequest(String linkToken, String password) {
	}

	/** 본문 {enc} 는 EncryptedCredentialBodyAdvice 가 풀어 준다 (purpose=register) */
	public record SetPasswordRequest(String password) {
	}

	@PostMapping("/api/v1/auth/oauth/login")
	public ApiResponse<LoginResponse> login(@RequestHeader(value = TS, required = false) String ts,
		@RequestHeader(value = SIG, required = false) String sig, @RequestBody String body) {
		return ApiResponse.ok(service.login(service.verifyBridge(ts, sig, body)));
	}

	/** 모바일 앱: 네이티브 Google 로그인의 ID 토큰. 응답은 웹 브리지와 같다 (refreshToken 본문 포함, 409 OAUTH_LINK_REQUIRED 동일) */
	@PostMapping("/api/v1/auth/oauth/google")
	public ApiResponse<LoginResponse> google(@RequestBody GoogleLoginRequest r) {
		return ApiResponse.ok(service.login(google.verify(r.idToken())));
	}

	@PostMapping("/api/v1/auth/oauth/link-confirm")
	public ApiResponse<LoginResponse> linkConfirm(@RequestBody LinkConfirmRequest r) {
		return ApiResponse.ok(service.linkConfirm(r.linkToken(), r.password()));
	}

	@GetMapping("/api/v1/account/oauth-links")
	public ApiResponse<Links> links() {
		return ApiResponse.ok(service.links(user()));
	}

	/** d94-web 이 NextAuth 로 소셜 인증을 마친 뒤 사용자 JWT + 브리지 서명 프로필로 부른다 */
	@PostMapping("/api/v1/account/oauth-links")
	public ApiResponse<Links> addLink(@RequestHeader(value = TS, required = false) String ts,
		@RequestHeader(value = SIG, required = false) String sig, @RequestBody String body) {
		return ApiResponse.ok(service.addLink(user(), service.verifyBridge(ts, sig, body)));
	}

	@DeleteMapping("/api/v1/account/oauth-links/{provider}")
	public ApiResponse<Links> removeLink(@PathVariable String provider) {
		return ApiResponse.ok(service.removeLink(user(), provider));
	}

	@PostMapping("/api/v1/account/password")
	public ApiResponse<Links> setPassword(@RequestBody SetPasswordRequest r) {
		return ApiResponse.ok(service.setPassword(user(), r.password()));
	}

	@ExceptionHandler(OAuthException.class)
	public ResponseEntity<ApiResponse<Object>> error(OAuthException e) {
		return errorResponse(e);
	}

	static ResponseEntity<ApiResponse<Object>> errorResponse(OAuthException e) {
		return ResponseEntity.status(e.getStatus()).body(ApiResponse.builder()
			.success(false).code(e.getError()).message(e.getMessage()).data(e.getData()).build());
	}

	private static String user() {
		return SecurityContextHolder.getContext().getAuthentication().getName();
	}
}
