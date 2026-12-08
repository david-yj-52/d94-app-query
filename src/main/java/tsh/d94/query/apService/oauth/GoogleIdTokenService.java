package tsh.d94.app.server.apService.oauth;

import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;

import tsh.d94.app.server.apService.oauth.SocialAuthService.Profile;

/**
 * 모바일 앱 Google 로그인. 앱은 브리지 secret 을 가질 수 없으므로(누구나 꺼내 위조 가능),
 * Google 이 서명한 ID 토큰을 받아 서명·만료·발급자·audience 를 직접 검증한 뒤 웹과 같은 Profile 로 바꾼다.
 * audience = d94-web 의 Google Web 클라이언트 ID (앱이 webClientId 로 지정하면 aud 가 그것이 된다).
 */
@Service
public class GoogleIdTokenService {

	private final GoogleIdTokenVerifier verifier;

	public GoogleIdTokenService(@Value("${application.oauth.google-client-ids:}") String clientIds) {
		List<String> audience = Arrays.stream(clientIds.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
		// 공개키는 verifier 가 Google 에서 받아 캐시한다 (Cache-Control 만료까지)
		this.verifier = audience.isEmpty() ? null
			: new GoogleIdTokenVerifier.Builder(new NetHttpTransport(), GsonFactory.getDefaultInstance())
			.setAudience(audience).build();
	}

	public Profile verify(String idToken) {
		if (verifier == null) {
			throw new OAuthException(503, "OAUTH_GOOGLE_DISABLED", "Google 로그인이 설정되지 않았습니다.");
		}
		GoogleIdToken token;
		try {
			token = idToken == null || idToken.isBlank() ? null : verifier.verify(idToken);
		} catch (Exception e) {
			// 형식 오류(IllegalArgument)·Google 공개키 조회 실패(IO) 모두 로그인 거절로
			token = null;
		}
		if (token == null) {
			throw new OAuthException(401, "OAUTH_GOOGLE_INVALID", "Google 인증 정보가 올바르지 않습니다. 다시 로그인하세요.");
		}
		return toProfile(token.getPayload());
	}

	static Profile toProfile(GoogleIdToken.Payload p) {
		return new Profile("GOOGLE", p.getSubject(), p.getEmail(), Boolean.TRUE.equals(p.getEmailVerified()),
			(String)p.get("name"), (String)p.get("picture"));
	}
}
