package tsh.d94.app.server.apService.oauth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import tsh.d94.app.server.data.orm.oauth.GsUserOAuthModel;
import tsh.d94.app.server.data.orm.oauth.GsUserOAuthRepo;
import tsh.d94.lib.core.apService.auth.JwtService;
import tsh.d94.lib.core.apService.auth.RefreshTokenService;
import tsh.d94.lib.core.apService.auth.dto.LoginResponse;
import tsh.d94.lib.core.config.ApplicationProperties;
import tsh.d94.lib.core.data.constant.UseStatCd;
import tsh.d94.lib.core.data.orm.usersAndPermissions.gsUser.GsUserModel;
import tsh.d94.lib.core.data.orm.usersAndPermissions.gsUser.GsUserRepo;

/**
 * 소셜 로그인(Google·GitHub) · 계정 연계. 소셜 인증 자체는 d94-web(NextAuth)이 하고,
 * 결과 프로필을 OAUTH_BRIDGE_SECRET HMAC 으로 서명해 보낸다 — 브라우저가 프로필을 위조하지 못하게.
 */
@Service
public class SocialAuthService {

	static final Set<String> PROVIDERS = Set.of("GOOGLE", "GITHUB");
	static final long BRIDGE_SKEW_SECONDS = 300;
	static final long LINK_TOKEN_SECONDS = 300;

	private final GsUserRepo users;
	private final GsUserOAuthRepo links;
	private final PasswordEncoder passwordEncoder;
	private final JwtService jwtService;
	private final RefreshTokenService refreshTokenService;
	private final UserDetailsService userDetailsService;
	private final ObjectMapper objectMapper;
	private final byte[] bridgeSecret;
	private final long jwtExpirationMs;

	public SocialAuthService(GsUserRepo users, GsUserOAuthRepo links, PasswordEncoder passwordEncoder,
		JwtService jwtService, RefreshTokenService refreshTokenService, UserDetailsService userDetailsService,
		ObjectMapper objectMapper,
		@Value("${application.oauth.bridge-secret:}") String bridgeSecret,
		@Value("${application.security.jwt.expiration}") long jwtExpirationMs) {
		this.users = users;
		this.links = links;
		this.passwordEncoder = passwordEncoder;
		this.jwtService = jwtService;
		this.refreshTokenService = refreshTokenService;
		this.userDetailsService = userDetailsService;
		this.objectMapper = objectMapper;
		this.bridgeSecret = bridgeSecret.getBytes(StandardCharsets.UTF_8);
		this.jwtExpirationMs = jwtExpirationMs;
	}

	/** d94-web 이 보낸 소셜 프로필. emailVerified 는 제공자가 확인한 이메일인지 */
	public record Profile(String provider, String providerUserId, String email, Boolean emailVerified,
		String name, String avatarUrl) {
	}

	public record LinkView(String provider, String providerEmail, LocalDateTime linkedAt) {
	}

	public record Links(boolean hasPassword, List<LinkView> links) {
	}

	// ---------------------------------------------------------------- 브리지 서명

	/** X-OAuth-Bridge-Signature = hex(HMAC-SHA256(secret, timestamp + "." + body)). 맞으면 본문을 Profile 로 */
	public Profile verifyBridge(String timestamp, String signature, String body) {
		if (bridgeSecret.length == 0) {
			throw new OAuthException(503, "OAUTH_BRIDGE_DISABLED", "소셜 로그인이 설정되지 않았습니다.");
		}
		long ts;
		try {
			ts = Long.parseLong(timestamp == null ? "" : timestamp);
		} catch (NumberFormatException e) {
			throw new OAuthException(401, "OAUTH_BRIDGE_INVALID", "서명이 올바르지 않습니다.");
		}
		if (Math.abs(Instant.now().getEpochSecond() - ts) > BRIDGE_SKEW_SECONDS || signature == null
			|| !MessageDigest.isEqual(hmac("bridge:" + timestamp + "." + body).getBytes(StandardCharsets.UTF_8),
			signature.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8))) {
			throw new OAuthException(401, "OAUTH_BRIDGE_INVALID", "서명이 올바르지 않습니다.");
		}
		Profile p;
		try {
			p = objectMapper.readValue(body, Profile.class);
		} catch (Exception e) {
			throw new OAuthException(400, "INVALID_PROFILE", "프로필 형식이 올바르지 않습니다.");
		}
		if (p.provider() == null || !PROVIDERS.contains(p.provider()) || p.providerUserId() == null
			|| p.providerUserId().isBlank()) {
			throw new OAuthException(400, "INVALID_PROFILE", "provider·providerUserId 가 필요합니다.");
		}
		return p;
	}

	// ---------------------------------------------------------------- 로그인 · 가입 · 연계 분기

	@Transactional
	public LoginResponse login(Profile p) {
		// Case 1: 이미 연계됨
		var linked = links.findByProviderAndProviderUserId(p.provider(), p.providerUserId());
		if (linked.isPresent()) {
			GsUserModel user = users.findById(linked.get().getUserId()).orElseThrow();
			if (user.getUseStatCd() != UseStatCd.Usable) {
				throw new OAuthException(403, "USER_DISABLED", "사용할 수 없는 계정입니다.");
			}
			return tokensFor(user);
		}
		if (p.email() == null || p.email().isBlank()) {
			throw new OAuthException(400, "EMAIL_REQUIRED", "소셜 계정에서 이메일을 받을 수 없습니다.");
		}
		// 미확인 이메일로는 연계도 가입도 하지 않는다 (남의 이메일 선점·탈취 방지)
		if (!Boolean.TRUE.equals(p.emailVerified())) {
			throw new OAuthException(400, "EMAIL_NOT_VERIFIED", "소셜 계정의 이메일이 확인되지 않았습니다.");
		}
		String email = normalizeEmail(p.email());
		var existing = users.findByEmail(email);
		if (existing.isPresent()) {
			// Case 2: 같은 이메일 계정 존재 → 자동 병합 금지, 비밀번호로 본인 확인 후 연계
			if (existing.get().getPwdHash() == null) {
				throw new OAuthException(409, "OAUTH_LINK_VIA_SETTINGS",
					"이미 다른 소셜 계정으로 가입된 이메일입니다. 그 계정으로 로그인한 뒤 설정 > 계정 연동에서 연결하세요.");
			}
			throw new OAuthException(409, "OAUTH_LINK_REQUIRED", "이미 가입된 이메일입니다. 비밀번호를 입력해 연결하세요.",
				Map.of("linkToken", linkToken(email, p), "email", email));
		}
		// Case 3: 신규 가입
		GsUserModel user;
		try {
			user = users.saveAndFlush(GsUserModel.builder()
				.email(email)
				.userNm(displayName(p.name(), email))
				.avatarUrl(p.avatarUrl() == null || p.avatarUrl().length() > 500 ? null : p.avatarUrl())
				.pwdHash(null)
				.srvId(ApplicationProperties.getApplicationServiceName())
				.tenant(ApplicationProperties.getApplicationTenant())
				.traceId("OAuthRegister")
				.useStatCd(UseStatCd.Usable)
				.evtNm("OAuthRegister")
				.prevEvntNm("None")
				.build());
		} catch (DataIntegrityViolationException e) {
			throw new OAuthException(409, "EMAIL_EXISTS", "이미 가입된 이메일입니다. 다시 시도하세요.");
		}
		saveLink(user.getObjId(), p);
		return tokensFor(user);
	}

	/** Case 2 마무리: linkToken + 기존 비밀번호 */
	@Transactional
	public LoginResponse linkConfirm(String linkToken, String password) {
		Map<?, ?> claims = parseLinkToken(linkToken);
		GsUserModel user = users.findByEmail((String)claims.get("e"))
			.filter(u -> u.getUseStatCd() == UseStatCd.Usable && u.getPwdHash() != null)
			.orElseThrow(() -> new OAuthException(400, "OAUTH_LINK_INVALID", "연결할 수 없는 계정입니다."));
		if (password == null || !passwordEncoder.matches(password, user.getPwdHash())) {
			throw new OAuthException(401, "INVALID_CREDENTIALS", "비밀번호가 올바르지 않습니다.");
		}
		Profile p = new Profile((String)claims.get("p"), (String)claims.get("u"), (String)claims.get("pe"), true, null,
			null);
		// linkToken 은 5분 안에 재사용될 수 있지만 같은 연결을 다시 만들 뿐이라 1회용 저장소를 두지 않는다
		if (links.findByProviderAndProviderUserId(p.provider(), p.providerUserId()).isEmpty()) {
			saveLink(user.getObjId(), p);
		}
		return tokensFor(user);
	}

	// ---------------------------------------------------------------- 설정 > 계정 연동 (로그인 사용자)

	public Links links(String email) {
		GsUserModel user = users.findByEmail(email).orElseThrow();
		return new Links(user.getPwdHash() != null, links.findByUserIdOrderByCreatedAt(user.getObjId()).stream()
			.map(l -> new LinkView(l.getProvider(), l.getProviderEmail(), l.getCreatedAt())).toList());
	}

	@Transactional
	public Links addLink(String email, Profile p) {
		GsUserModel user = users.findByEmail(email).orElseThrow();
		var other = links.findByProviderAndProviderUserId(p.provider(), p.providerUserId());
		if (other.isPresent()) {
			if (!other.get().getUserId().equals(user.getObjId())) {
				throw new OAuthException(409, "OAUTH_ALREADY_LINKED_TO_OTHER", "이 소셜 계정은 다른 사용자에게 연결되어 있습니다.");
			}
			return links(email);
		}
		boolean sameProvider = links.findByUserIdOrderByCreatedAt(user.getObjId()).stream()
			.anyMatch(l -> l.getProvider().equals(p.provider()));
		if (sameProvider) {
			throw new OAuthException(409, "OAUTH_PROVIDER_ALREADY_LINKED", "이미 같은 제공자의 다른 계정이 연결되어 있습니다.");
		}
		saveLink(user.getObjId(), p);
		return links(email);
	}

	@Transactional
	public Links removeLink(String email, String provider) {
		GsUserModel user = users.findByEmail(email).orElseThrow();
		List<GsUserOAuthModel> mine = links.findByUserIdOrderByCreatedAt(user.getObjId());
		GsUserOAuthModel target = mine.stream().filter(l -> l.getProvider().equalsIgnoreCase(provider)).findFirst()
			.orElseThrow(() -> new jakarta.persistence.EntityNotFoundException("연결된 계정이 없습니다."));
		if (user.getPwdHash() == null && mine.size() <= 1) {
			throw new OAuthException(400, "LAST_LOGIN_METHOD", "마지막 로그인 수단은 해제할 수 없습니다. 먼저 비밀번호를 설정하세요.");
		}
		links.delete(target);
		return links(email);
	}

	/** 소셜 전용 가입자만 — 비밀번호 변경 기능이 아니다 */
	@Transactional
	public Links setPassword(String email, String password) {
		GsUserModel user = users.findByEmail(email).orElseThrow();
		if (user.getPwdHash() != null) {
			throw new OAuthException(409, "PASSWORD_ALREADY_SET", "이미 비밀번호가 설정되어 있습니다.");
		}
		// RegisterRequest 와 같은 규칙
		if (password == null || password.length() < 8 || password.length() > 72
			|| !password.matches("^(?=.*[a-zA-Z])(?=.*\\d).*$")) {
			throw new OAuthException(400, "INVALID_PASSWORD", "비밀번호는 8~72자, 영문과 숫자를 포함해야 합니다.");
		}
		user.setPwdHash(passwordEncoder.encode(password));
		user.setPrevEvntNm(user.getEvtNm());
		user.setEvtNm("SetPassword");
		users.save(user);
		return links(email);
	}

	// ---------------------------------------------------------------- 내부

	private void saveLink(String userId, Profile p) {
		links.saveAndFlush(GsUserOAuthModel.builder()
			.userId(userId)
			.provider(p.provider())
			.providerUserId(p.providerUserId())
			.providerEmail(p.email() == null ? null : normalizeEmail(p.email()))
			.srvId(ApplicationProperties.getApplicationServiceName())
			.tenant(ApplicationProperties.getApplicationTenant())
			.traceId("OAuthLink")
			.useStatCd(UseStatCd.Usable)
			.evtNm("OAuthLink")
			.prevEvntNm("None")
			.build());
	}

	/** lib-core AuthService.login 과 같은 토큰 (d94-web 세션이 그대로 쓴다) */
	private LoginResponse tokensFor(GsUserModel user) {
		String access = jwtService.generateAccessToken(userDetailsService.loadUserByUsername(user.getEmail()));
		String refresh = jwtService.generateRefreshToken();
		refreshTokenService.saveRefreshToken(refresh, user.getObjId());
		return LoginResponse.builder()
			.accessToken(access)
			.refreshToken(refresh)
			.tokenType("Bearer")
			.expiresIn(jwtExpirationMs / 1000)
			.build();
	}

	String linkToken(String email, Profile p) {
		try {
			String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(objectMapper.writeValueAsBytes(
				Map.of("e", email, "p", p.provider(), "u", p.providerUserId(), "pe", normalizeEmail(p.email()),
					"exp", Instant.now().getEpochSecond() + LINK_TOKEN_SECONDS)));
			return payload + "." + hmac("link:" + payload);
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private Map<?, ?> parseLinkToken(String token) {
		int dot = token == null ? -1 : token.indexOf('.');
		if (dot < 0 || !MessageDigest.isEqual(hmac("link:" + token.substring(0, dot)).getBytes(StandardCharsets.UTF_8),
			token.substring(dot + 1).getBytes(StandardCharsets.UTF_8))) {
			throw new OAuthException(400, "OAUTH_LINK_INVALID", "연결 요청이 올바르지 않습니다. 다시 로그인하세요.");
		}
		try {
			Map<?, ?> claims = objectMapper.readValue(Base64.getUrlDecoder().decode(token.substring(0, dot)), Map.class);
			if (((Number)claims.get("exp")).longValue() < Instant.now().getEpochSecond()) {
				throw new OAuthException(400, "OAUTH_LINK_EXPIRED", "연결 요청이 만료되었습니다. 다시 로그인하세요.");
			}
			return claims;
		} catch (OAuthException e) {
			throw e;
		} catch (Exception e) {
			throw new OAuthException(400, "OAUTH_LINK_INVALID", "연결 요청이 올바르지 않습니다. 다시 로그인하세요.");
		}
	}

	private String hmac(String data) {
		if (bridgeSecret.length == 0) {
			throw new OAuthException(503, "OAUTH_BRIDGE_DISABLED", "소셜 로그인이 설정되지 않았습니다.");
		}
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(bridgeSecret, "HmacSHA256"));
			return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	static String displayName(String name, String email) {
		String n = name == null ? "" : name.strip();
		if (n.length() < 2) {
			n = email.substring(0, email.indexOf('@'));
		}
		return n.length() < 2 ? email : n.substring(0, Math.min(100, n.length()));
	}

	private static String normalizeEmail(String email) {
		return email.trim().toLowerCase(Locale.ROOT);
	}
}
