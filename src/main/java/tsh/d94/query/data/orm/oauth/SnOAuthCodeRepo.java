package tsh.d94.app.server.data.orm.oauth;

import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SnOAuthCodeRepo extends JpaRepository<SnOAuthCodeModel, String> {

	Optional<SnOAuthCodeModel> findByCodeHash(String codeHash);

	/** 1회 사용 보장: 아직 안 쓴 코드만 표시. 1 이면 이번 요청이 처음 */
	@Modifying
	@Query("UPDATE SnOAuthCodeModel c SET c.usedAt = :now WHERE c.objId = :id AND c.usedAt IS NULL")
	int markUsed(@Param("id") String id, @Param("now") LocalDateTime now);
}
