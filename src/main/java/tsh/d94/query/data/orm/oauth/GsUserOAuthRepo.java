package tsh.d94.app.server.data.orm.oauth;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface GsUserOAuthRepo extends JpaRepository<GsUserOAuthModel, String> {

	Optional<GsUserOAuthModel> findByProviderAndProviderUserId(String provider, String providerUserId);

	List<GsUserOAuthModel> findByUserIdOrderByCreatedAt(String userId);
}
