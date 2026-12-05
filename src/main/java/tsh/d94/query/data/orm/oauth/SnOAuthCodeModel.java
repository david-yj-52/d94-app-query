package tsh.d94.app.server.data.orm.oauth;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import tsh.d94.app.server.constant.ApTableName;

/** 1회용 Authorization Code. 원문은 저장하지 않는다. ponytail: BaseModel 미사용 — 5분짜리 행에 감사 컬럼은 군더더기 */
@Entity
@Table(name = ApTableName.SN_OAUTH_CODE)
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SnOAuthCodeModel {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	@Column(name = "OBJ_ID")
	private String objId;

	@Column(name = "CODE_HASH", length = 64, nullable = false, columnDefinition = "CHAR(64)")
	private String codeHash;

	@Column(name = "CLIENT_ID", length = 100, nullable = false)
	private String clientId;

	/** GS_USER.OBJ_ID */
	@Column(name = "USER_ID", length = 100, nullable = false)
	private String userId;

	@Column(name = "REDIRECT_URI", nullable = false, columnDefinition = "TEXT")
	private String redirectUri;

	@Column(name = "SCOPES", length = 255, nullable = false)
	private String scopes;

	@Column(name = "CODE_CHALLENGE", length = 255, nullable = false)
	private String codeChallenge;

	@Column(name = "EXPIRES_AT", nullable = false)
	private LocalDateTime expiresAt;

	@Column(name = "USED_AT")
	private LocalDateTime usedAt;

	@Column(name = "CREATED_AT", nullable = false, insertable = false, updatable = false)
	private LocalDateTime createdAt;
}
