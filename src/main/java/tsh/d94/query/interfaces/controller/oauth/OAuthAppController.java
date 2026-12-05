package tsh.d94.app.server.interfaces.controller.oauth;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;
import tsh.d94.app.server.apService.oauth.OAuthException;
import tsh.d94.app.server.apService.oauth.OAuthServerService;
import tsh.d94.app.server.apService.oauth.OAuthServerService.ClientView;
import tsh.d94.app.server.apService.oauth.OAuthServerService.Connection;
import tsh.d94.lib.core.interfaces.rest.ApiResponse;

/**
 * d94-web 동의 화면 · 연결된 AI 앱 관리. JWT 로그인으로만 — API 토큰 범위(ApiTokenScope)에 없어 토큰으로는 403.
 */
@RestController
@RequestMapping("/api/v1/oauth")
@RequiredArgsConstructor
public class OAuthAppController {

	private final OAuthServerService service;

	public record AuthorizeRequest(String clientId, String redirectUri, String scope, String codeChallenge,
		String codeChallengeMethod, String state) {
	}

	@GetMapping("/clients/{clientId}")
	public ApiResponse<ClientView> client(@PathVariable String clientId,
		@RequestParam(name = "redirect_uri", required = false) String redirectUri) {
		return ApiResponse.ok(service.client(clientId, redirectUri));
	}

	@PostMapping("/authorize")
	public ApiResponse<Map<String, String>> authorize(@RequestBody AuthorizeRequest r) {
		return ApiResponse.ok(Map.of("redirectUrl", service.authorize(user(), r.clientId(), r.redirectUri(), r.scope(),
			r.codeChallenge(), r.codeChallengeMethod(), r.state())));
	}

	@GetMapping("/tokens")
	public ApiResponse<List<Connection>> connections() {
		return ApiResponse.ok(service.connections(user()));
	}

	@DeleteMapping("/tokens/{familyId}")
	public ResponseEntity<Void> disconnect(@PathVariable String familyId) {
		service.disconnect(user(), familyId);
		return ResponseEntity.noContent().build();
	}

	@ExceptionHandler(OAuthException.class)
	public ResponseEntity<ApiResponse<Object>> error(OAuthException e) {
		return SocialAuthController.errorResponse(e);
	}

	private static String user() {
		return SecurityContextHolder.getContext().getAuthentication().getName();
	}
}
