package tsh.d94.app.server.data.orm.oauth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;
import tsh.d94.app.server.constant.ApTableName;
import tsh.d94.lib.core.data.orm.common.model.BaseModel;

/** 사용자-소셜 계정 연계. 해제는 행 삭제 */
@Entity
@Table(name = ApTableName.GS_USER_OAUTH)
@Getter
@Setter
@NoArgsConstructor
@SuperBuilder
public class GsUserOAuthModel extends BaseModel {

	@Column(name = "USER_ID", length = 100, nullable = false)
	private String userId;

	/** GOOGLE | GITHUB */
	@Column(name = "PROVIDER", length = 30, nullable = false)
	private String provider;

	@Column(name = "PROVIDER_USER_ID", length = 255, nullable = false)
	private String providerUserId;

	@Column(name = "PROVIDER_EMAIL", length = 255)
	private String providerEmail;
}
