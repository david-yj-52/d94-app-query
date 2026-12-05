package tsh.d94.app.server.apService.oauth;

import java.time.Duration;
import java.time.LocalDateTime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Server UMD 의 API 토큰 allowlist(AP-02 Redis, {@code d94:api-token:active:{sha256}}) 에 OAuth 토큰을 즉시 반영한다.
 * d94-query 기본 Redis(delap redis-cira)와 다른 인스턴스라 연결을 따로 둔다. 키 형식은 d94-mcp token_sync.py 와 같다.
 * ponytail: host 가 비면 비활성(로컬·테스트). 운영에서 비우면 발급 직후 UMD 401 → token_sync 배치(1h) 뒤에야 통과.
 */
@Slf4j
@Component
public class AllowlistCache {

	static final String PREFIX = "d94:api-token:active:";

	private final StringRedisTemplate redis;

	public AllowlistCache(
		@Value("${application.oauth.allowlist-redis.host:}") String host,
		@Value("${application.oauth.allowlist-redis.port:6379}") int port,
		@Value("${application.oauth.allowlist-redis.password:}") String password) {
		if (host.isBlank()) {
			log.warn("application.oauth.allowlist-redis.host 가 비어 있어 OAuth 토큰을 UMD allowlist 에 즉시 반영하지 않습니다.");
			this.redis = null;
			return;
		}
		RedisStandaloneConfiguration conf = new RedisStandaloneConfiguration(host, port);
		if (!password.isBlank()) {
			conf.setPassword(password);
		}
		LettuceConnectionFactory factory = new LettuceConnectionFactory(conf);
		factory.afterPropertiesSet();
		this.redis = new StringRedisTemplate(factory);
	}

	/** 실패하면 예외 — 발급을 실패시켜 "발급됐는데 UMD 에서 401" 상태를 만들지 않는다 */
	public void add(String tokenHash, LocalDateTime expiresAt) {
		if (redis == null) {
			return;
		}
		Duration ttl = Duration.between(LocalDateTime.now(), expiresAt);
		redis.opsForValue().set(PREFIX + tokenHash,
			"{\"service\":\"oauth\",\"expiresAt\":\"" + expiresAt + "\"}", ttl.isNegative() ? Duration.ofSeconds(1) : ttl);
	}

	/** 실패해도 진행 — d94-query 가 최종 검증(폐기 → 401)하고 token_sync 가 키를 정리한다 */
	public void remove(String tokenHash) {
		if (redis == null) {
			return;
		}
		try {
			redis.delete(PREFIX + tokenHash);
		} catch (RuntimeException e) {
			log.warn("allowlist DEL 실패 ({}…): {}", tokenHash.substring(0, 8), e.getMessage());
		}
	}
}
