package tsh.d94.app.server.apService.oauth;

import static tsh.d94.app.server.apService.apiToken.ApiTokenService.sha256;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

import lombok.RequiredArgsConstructor;
import tsh.d94.app.server.data.orm.apiToken.snApiToken.SnApiTokenModel;
import tsh.d94.app.server.data.orm.apiToken.snApiToken.SnApiTokenRepo;
import tsh.d94.app.server.data.orm.oauth.SnOAuthClientModel;
import tsh.d94.app.server.data.orm.oauth.SnOAuthClientRepo;
import tsh.d94.app.server.data.orm.oauth.SnOAuthCodeModel;
import tsh.d94.app.server.data.orm.oauth.SnOAuthCodeRepo;
import tsh.d94.lib.core.config.ApplicationProperties;
import tsh.d94.lib.core.data.constant.UseStatCd;
import tsh.d94.lib.core.data.orm.usersAndPermissions.gsUser.GsUserModel;
import tsh.d94.lib.core.data.orm.usersAndPermissions.gsUser.GsUserRepo;

/**
 * 외부 AI 용 OAuth 2.1 인가 서버: DCR(RFC 7591) · Authorization Code + PKCE S256 · Refresh Rotation · 폐기(RFC 7009).
 * Access Token 은 SN_API_TOKEN 행(d94_ 토큰)이라 검증은 기존 ApiTokenFilter → ApiTokenService.authenticate 가 한다.
 */
@Service
@RequiredArgsConstructor
public class OAuthServerService {

	public static final List<String> SUPPORTED_SCOPES =
		List.of("docs:read", "docs:write", "cira:read", "cira:write", "offline_access");
	static final String OFFLINE = "offline_access";
	static final long ACCESS_SECONDS = 3600;
	static final int REFRESH_DAYS = 30;
	static final int CODE_MINUTES = 5;
	/** ponytail: 전체 DCR 등록 수 상한(시간당). 한 곳이 몰아 등록하면 한 시간 동안 남도 막힘 → 필요하면 IP 별(UMD 가 붙인 X-Forwarded-For 끝 값)로 */
	static final int DCR_PER_HOUR = 50;
	private static final SecureRandom RANDOM = new SecureRandom();

	private final SnOAuthClientRepo clients;
	private final SnOAuthCodeRepo codes;
	private final SnApiTokenRepo tokens;
	private final GsUserRepo users;
	private final AllowlistCache allowlist;

	public record ClientView(String clientId, String clientName, List<String> scopes) {
	}

	public record TokenResponse(String accessToken, String refreshToken, long expiresIn, String scope) {
	}

	public record Connection(String familyId, String clientId, String clientName, String scope,
		LocalDateTime connectedAt, LocalDateTime lastUsedAt) {
	}

	// ---------------------------------------------------------------- DCR

	@Transactional
	public Map<String, Object> register(Map<String, Object> req) {
		List<String> redirectUris = stringList(req.get("redirect_uris"));
		if (redirectUris.isEmpty() || !redirectUris.stream().allMatch(OAuthServerService::allowedRedirect)) {
			throw new OAuthException(400, "invalid_redirect_uri", "redirect_uris 는 https:// 또는 http://localhost 만 허용합니다.");
		}
		List<String> grants = req.get("grant_types") == null ? List.of("authorization_code", "refresh_token")
			: stringList(req.get("grant_types"));
		if (!Set.of("authorization_code", "refresh_token").containsAll(grants)) {
			throw new OAuthException(400, "invalid_client_metadata", "grant_types 는 authorization_code, refresh_token 만 지원합니다.");
		}
		if (clients.countByClientTypeAndCreatedAtAfter(SnOAuthClientModel.DYNAMIC, LocalDateTime.now().minusHours(1))
			>= DCR_PER_HOUR) {
			throw new OAuthException(429, "temporarily_unavailable", "클라이언트 등록이 너무 많습니다. 잠시 후 다시 시도하세요.");
		}
		String name = req.get("client_name") instanceof String s && !s.isBlank()
			? s.strip().substring(0, Math.min(150, s.strip().length())) : "MCP Client";

		SnOAuthClientModel c = clients.save(SnOAuthClientModel.builder()
			.clientId(UUID.randomUUID().toString())
			.clientNm(name)
			.clientType(SnOAuthClientModel.DYNAMIC)
			.redirectUris(String.join(" ", redirectUris))
			.scopes(String.join(" ", SUPPORTED_SCOPES))
			.srvId(ApplicationProperties.getApplicationServiceName())
			.tenant(ApplicationProperties.getApplicationTenant())
			.traceId("OAuthRegister")
			.useStatCd(UseStatCd.Usable)
			.evtNm("OAuthRegister")
			.prevEvntNm("None")
			.build());

		Map<String, Object> res = new LinkedHashMap<>();
		res.put("client_id", c.getClientId());
		res.put("client_id_issued_at", System.currentTimeMillis() / 1000);
		res.put("client_name", c.getClientNm());
		res.put("redirect_uris", redirectUris);
		res.put("grant_types", grants);
		res.put("response_types", List.of("code"));
		// DCR 은 public client 만 (PKCE 로 보호). secret 이 필요한 플랫폼은 STATIC 으로 SQL 등록
		res.put("token_endpoint_auth_method", "none");
		res.put("scope", c.getScopes());
		return res;
	}

	static boolean allowedRedirect(String uri) {
		try {
			URI u = URI.create(uri);
			if (u.getFragment() != null || u.getHost() == null) {
				return false;
			}
			return "https".equals(u.getScheme())
				|| "http".equals(u.getScheme()) && Set.of("localhost", "127.0.0.1").contains(u.getHost());
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	// ---------------------------------------------------------------- 동의 화면 (d94-web, 사용자 JWT)

	public ClientView client(String clientId, String redirectUri) {
		SnOAuthClientModel c = usableClient(clientId);
		if (redirectUri != null && !c.redirectUriList().contains(redirectUri)) {
			throw new OAuthException(400, "invalid_redirect_uri", "등록되지 않은 redirect_uri 입니다.");
		}
		return new ClientView(c.getClientId(), c.getClientNm(), List.of(c.getScopes().split(" ")));
	}

	/** 사용자가 승인 → 코드 발급. 돌려주는 값은 브라우저를 보낼 redirect_uri?code=&state= */
	@Transactional
	public String authorize(String userEmail, String clientId, String redirectUri, String scope,
		String codeChallenge, String codeChallengeMethod, String state) {
		SnOAuthClientModel c = usableClient(clientId);
		if (redirectUri == null || !c.redirectUriList().contains(redirectUri)) {
			throw new OAuthException(400, "invalid_redirect_uri", "등록되지 않은 redirect_uri 입니다.");
		}
		if (!"S256".equals(codeChallengeMethod) || codeChallenge == null || codeChallenge.length() < 43) {
			throw new OAuthException(400, "invalid_request", "PKCE code_challenge(S256) 가 필요합니다.");
		}
		String granted = grantedScopes(scope, c);
		GsUserModel user = users.findByEmail(userEmail).orElseThrow();

		String raw = randomToken("");
		codes.save(SnOAuthCodeModel.builder()
			.codeHash(sha256(raw))
			.clientId(clientId)
			.userId(user.getObjId())
			.redirectUri(redirectUri)
			.scopes(granted)
			.codeChallenge(codeChallenge)
			.expiresAt(LocalDateTime.now().plusMinutes(CODE_MINUTES))
			.build());
		UriComponentsBuilder b = UriComponentsBuilder.fromUriString(redirectUri).queryParam("code", raw);
		if (state != null) {
			b.queryParam("state", state);
		}
		return b.encode().build().toUriString();
	}

	/** 요청 스코프 ∩ 클라이언트 허용 스코프. 비면(스코프 미지정) 클라이언트 허용 전체 */
	static String grantedScopes(String requested, SnOAuthClientModel c) {
		Set<String> allowed = Set.of(c.getScopes().split(" "));
		if (requested == null || requested.isBlank()) {
			return c.getScopes();
		}
		Set<String> req = new LinkedHashSet<>(Arrays.asList(requested.trim().split("\\s+")));
		if (!allowed.containsAll(req)) {
			throw new OAuthException(400, "invalid_scope", "지원하지 않는 스코프입니다: " + requested);
		}
		return String.join(" ", req);
	}

	// ---------------------------------------------------------------- 토큰 엔드포인트

	@Transactional(noRollbackFor = OAuthException.class) // 재사용 감지 시 family 폐기는 오류 응답과 함께 커밋돼야 한다
	public TokenResponse token(Map<String, String> p) {
		String grant = p.get("grant_type");
		if ("authorization_code".equals(grant)) {
			return exchangeCode(p);
		}
		if ("refresh_token".equals(grant)) {
			return refresh(p);
		}
		throw new OAuthException(400, "unsupported_grant_type", "지원하지 않는 grant_type 입니다.");
	}

	private TokenResponse exchangeCode(Map<String, String> p) {
		SnOAuthClientModel c = authenticateClient(p);
		SnOAuthCodeModel code = p.get("code") == null ? null : codes.findByCodeHash(sha256(p.get("code"))).orElse(null);
		LocalDateTime now = LocalDateTime.now();
		// ponytail: 코드 재사용 시 그 코드로 발급한 토큰까지 폐기하지는 않는다(OAuth 2.1 SHOULD). 코드 5분·PKCE 로 위험 낮음
		if (code == null || !code.getClientId().equals(c.getClientId()) || !code.getExpiresAt().isAfter(now)
			|| codes.markUsed(code.getObjId(), now) != 1) {
			throw new OAuthException(400, "invalid_grant", "유효하지 않은 authorization code 입니다.");
		}
		if (!Objects.equals(code.getRedirectUri(), p.get("redirect_uri"))) {
			throw new OAuthException(400, "invalid_grant", "redirect_uri 가 일치하지 않습니다.");
		}
		if (!pkceMatches(p.get("code_verifier"), code.getCodeChallenge())) {
			throw new OAuthException(400, "invalid_grant", "code_verifier 가 일치하지 않습니다.");
		}
		GsUserModel user = users.findById(code.getUserId())
			.filter(u -> u.getUseStatCd() == UseStatCd.Usable)
			.orElseThrow(() -> new OAuthException(400, "invalid_grant", "사용할 수 없는 사용자입니다."));
		return issue(user.getEmail(), c, code.getScopes(), UUID.randomUUID().toString(), user.getTenant());
	}

	private TokenResponse refresh(Map<String, String> p) {
		SnOAuthClientModel c = authenticateClient(p);
		String raw = p.get("refresh_token");
		SnApiTokenModel old = raw == null ? null : tokens.findByRefreshTokenHash(sha256(raw)).orElse(null);
		LocalDateTime now = LocalDateTime.now();
		if (old == null || !c.getClientId().equals(old.getClientId())) {
			throw new OAuthException(400, "invalid_grant", "유효하지 않은 refresh token 입니다.");
		}
		if (old.getRevokedAt() != null) {
			// 이미 회전된 토큰이 다시 왔다 = 유출 의심 → 계보 전체 폐기
			revokeFamily(old.getFamilyId());
			throw new OAuthException(400, "invalid_grant", "이미 사용된 refresh token 입니다.");
		}
		if (old.getRefreshExpiresAt() == null || !old.getRefreshExpiresAt().isAfter(now)) {
			throw new OAuthException(400, "invalid_grant", "만료된 refresh token 입니다.");
		}
		if (!users.findByEmail(old.getOwnerId()).map(u -> u.getUseStatCd() == UseStatCd.Usable).orElse(false)) {
			throw new OAuthException(400, "invalid_grant", "사용할 수 없는 사용자입니다.");
		}
		revoke(old, "RotateOAuthToken");
		return issue(old.getOwnerId(), c, old.getScopes(), old.getFamilyId(), old.getTenant());
	}

	private TokenResponse issue(String ownerEmail, SnOAuthClientModel c, String scopes, String familyId, String tenant) {
		LocalDateTime now = LocalDateTime.now();
		String access = randomToken("d94_oauth_");
		String refresh = Set.of(scopes.split(" ")).contains(OFFLINE) ? randomToken("d94r_") : null;
		SnApiTokenModel t = tokens.save(SnApiTokenModel.builder()
			.ownerId(ownerEmail)
			.serviceCd("oauth")
			.accessCd("SCOPED")
			.tokenNm(c.getClientNm().substring(0, Math.min(100, c.getClientNm().length())))
			.tokenHash(sha256(access))
			.tokenPrefix(access.substring(0, 12))
			.expiresAt(now.plusSeconds(ACCESS_SECONDS))
			.scopes(scopes)
			.clientId(c.getClientId())
			.familyId(familyId)
			.refreshTokenHash(refresh == null ? null : sha256(refresh))
			.refreshExpiresAt(refresh == null ? null : now.plusDays(REFRESH_DAYS))
			.srvId(ApplicationProperties.getApplicationServiceName())
			.tenant(tenant)
			.traceId("IssueOAuthToken")
			.useStatCd(UseStatCd.Usable)
			.evtNm("IssueOAuthToken")
			.prevEvntNm("None")
			.build());
		allowlist.add(t.getTokenHash(), t.getExpiresAt());
		return new TokenResponse(access, refresh, ACCESS_SECONDS, scopes);
	}

	/** public client 는 client_id 만, STATIC 은 client_secret 도 */
	private SnOAuthClientModel authenticateClient(Map<String, String> p) {
		SnOAuthClientModel c = p.get("client_id") == null ? null
			: clients.findByClientId(p.get("client_id")).filter(x -> x.getUseStatCd() == UseStatCd.Usable).orElse(null);
		if (c == null) {
			throw new OAuthException(401, "invalid_client", "알 수 없는 client_id 입니다.");
		}
		if (c.getClientSecretHash() != null && (p.get("client_secret") == null
			|| !MessageDigest.isEqual(c.getClientSecretHash().getBytes(StandardCharsets.UTF_8),
			sha256(p.get("client_secret")).getBytes(StandardCharsets.UTF_8)))) {
			throw new OAuthException(401, "invalid_client", "client_secret 이 일치하지 않습니다.");
		}
		return c;
	}

	static boolean pkceMatches(String verifier, String challenge) {
		if (verifier == null || verifier.length() < 43 || verifier.length() > 128) {
			return false;
		}
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
			String computed = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
			return MessageDigest.isEqual(computed.getBytes(StandardCharsets.US_ASCII),
				challenge.getBytes(StandardCharsets.US_ASCII));
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	// ---------------------------------------------------------------- 폐기 · 연결된 앱

	/** RFC 7009: 모르는 토큰이어도 200. access·refresh 어느 쪽이 와도 그 계보 전체를 끊는다 */
	@Transactional
	public void revokeToken(String raw) {
		if (raw == null || raw.isBlank()) {
			return;
		}
		String hash = sha256(raw);
		tokens.findByTokenHash(hash).or(() -> tokens.findByRefreshTokenHash(hash))
			.filter(t -> t.getFamilyId() != null)
			.ifPresent(t -> revokeFamily(t.getFamilyId()));
	}

	public List<Connection> connections(String ownerEmail) {
		Map<String, Connection> byFamily = new LinkedHashMap<>();
		LocalDateTime now = LocalDateTime.now();
		for (SnApiTokenModel t : tokens.findByOwnerIdAndClientIdIsNotNullAndRevokedAtIsNullOrderByCreatedAtDesc(ownerEmail)) {
			boolean alive = t.getExpiresAt().isAfter(now) || t.getRefreshExpiresAt() != null && t.getRefreshExpiresAt().isAfter(now);
			if (alive) {
				byFamily.putIfAbsent(t.getFamilyId(), new Connection(t.getFamilyId(), t.getClientId(), t.getTokenNm(),
					t.getScopes(), t.getCreatedAt(), t.getLastUsedAt()));
			}
		}
		return new ArrayList<>(byFamily.values());
	}

	/** 남의 계보는 404 */
	@Transactional
	public void disconnect(String ownerEmail, String familyId) {
		List<SnApiTokenModel> live = tokens.findByFamilyIdAndRevokedAtIsNull(familyId);
		if (live.isEmpty() || !live.stream().allMatch(t -> ownerEmail.equals(t.getOwnerId()))) {
			throw new jakarta.persistence.EntityNotFoundException("연결을 찾을 수 없습니다.");
		}
		live.forEach(t -> revoke(t, "DisconnectOAuthApp"));
	}

	private void revokeFamily(String familyId) {
		tokens.findByFamilyIdAndRevokedAtIsNull(familyId).forEach(t -> revoke(t, "RevokeOAuthFamily"));
	}

	private void revoke(SnApiTokenModel t, String event) {
		t.setRevokedAt(LocalDateTime.now());
		t.setPrevEvntNm(t.getEvtNm());
		t.setEvtNm(event);
		tokens.save(t);
		allowlist.remove(t.getTokenHash());
	}

	private SnOAuthClientModel usableClient(String clientId) {
		return clientId == null ? failClient() : clients.findByClientId(clientId)
			.filter(c -> c.getUseStatCd() == UseStatCd.Usable)
			.orElseGet(OAuthServerService::failClient);
	}

	private static SnOAuthClientModel failClient() {
		throw new OAuthException(400, "invalid_client", "알 수 없는 client_id 입니다.");
	}

	private static List<String> stringList(Object v) {
		if (!(v instanceof List<?> list)) {
			return List.of();
		}
		return list.stream().filter(String.class::isInstance).map(String.class::cast).toList();
	}

	static String randomToken(String prefix) {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
