package tsh.d94.app.server.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * 외부 AI 서버가 토큰 없이 부르는 OAuth 공개 엔드포인트(메타데이터·DCR·토큰·폐기). lib-core JWT 체인보다 먼저.
 * 보호는 엔드포인트 자체(PKCE·code·refresh token·client_secret)가 한다.
 */
@Configuration
public class OAuthSecurityConfig {

	@Bean
	@Order(1)
	public SecurityFilterChain oauthPublicSecurityFilterChain(HttpSecurity http) throws Exception {
		http
			.securityMatcher("/oauth/**", "/.well-known/**")
			.csrf(AbstractHttpConfigurer::disable)
			.cors(Customizer.withDefaults())
			.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
		return http.build();
	}
}
