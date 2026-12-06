package tsh.d94.app.server.data.orm.oauth;

import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SnOAuthClientRepo extends JpaRepository<SnOAuthClientModel, String> {

	Optional<SnOAuthClientModel> findByClientId(String clientId);

	long countByClientTypeAndCreatedAtAfter(String clientType, LocalDateTime since);
}
