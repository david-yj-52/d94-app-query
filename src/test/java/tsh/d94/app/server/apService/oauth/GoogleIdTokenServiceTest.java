package tsh.d94.app.server.apService.oauth;

import static org.assertj.core.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;

/** 네트워크 없이 확인 가능한 거절 경로 + 프로필 변환. 서명 검증 자체는 google-api-client 몫 */
class GoogleIdTokenServiceTest {

	static final String WEB_CLIENT = "web-client.apps.googleusercontent.com";

	@Test
	void disabledWithoutClientIds() {
		assertThatThrownBy(() -> new GoogleIdTokenService(" , ").verify("x"))
			.isInstanceOf(OAuthException.class).hasFieldOrPropertyWithValue("status", 503);
	}

	@Test
	void rejectsMalformedBlankAndWrongAudience() {
		GoogleIdTokenService s = new GoogleIdTokenService("other, " + WEB_CLIENT);
		for (String bad : new String[] {null, " ", "not-a-jwt", token("someone-else.apps.googleusercontent.com"),
			token(WEB_CLIENT).replace("accounts.google.com", "evil.example")}) {
			assertThatThrownBy(() -> s.verify(bad)).isInstanceOf(OAuthException.class)
				.hasFieldOrPropertyWithValue("error", "OAUTH_GOOGLE_INVALID");
		}
	}

	@Test
	void mapsPayloadToGoogleProfile() {
		GoogleIdToken.Payload p = new GoogleIdToken.Payload().setSubject("123").setEmail("a@gmail.com")
			.setEmailVerified(true);
		p.set("name", "Kim");
		p.set("picture", "https://lh3/x.png");
		assertThat(GoogleIdTokenService.toProfile(p))
			.isEqualTo(new SocialAuthService.Profile("GOOGLE", "123", "a@gmail.com", true, "Kim", "https://lh3/x.png"));
		assertThat(GoogleIdTokenService.toProfile(new GoogleIdToken.Payload().setSubject("1")).emailVerified()).isFalse();
	}

	/** 서명은 가짜 — audience·issuer 단계에서 먼저 거절되는지 보는 용도 */
	private static String token(String aud) {
		long now = Instant.now().getEpochSecond();
		return b64("{\"alg\":\"RS256\",\"kid\":\"k\"}") + "." + b64("{\"iss\":\"https://accounts.google.com\",\"aud\":\"" + aud
			+ "\",\"sub\":\"1\",\"iat\":" + now + ",\"exp\":" + (now + 600) + "}") + ".AAAA";
	}

	private static String b64(String s) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
	}
}
