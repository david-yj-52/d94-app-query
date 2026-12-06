package tsh.d94.app.server.data.orm.oauth;

import java.util.Arrays;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;
import tsh.d94.app.server.constant.ApTableName;
import tsh.d94.lib.core.data.orm.common.model.BaseModel;

/** OAuth 클라이언트. DYNAMIC = DCR public client, STATIC = SQL 로 등록(client_secret) */
@Entity
@Table(name = ApTableName.SN_OAUTH_CLIENT)
@Getter
@Setter
@NoArgsConstructor
@SuperBuilder
public class SnOAuthClientModel extends BaseModel {

	public static final String DYNAMIC = "DYNAMIC";

	@Column(name = "CLIENT_ID", length = 100, nullable = false)
	private String clientId;

	@Column(name = "CLIENT_SECRET_HASH", length = 64, columnDefinition = "CHAR(64)")
	private String clientSecretHash;

	@Column(name = "CLIENT_NM", length = 150, nullable = false)
	private String clientNm;

	@Column(name = "CLIENT_TYPE", length = 20, nullable = false)
	private String clientType;

	/** 공백 구분 */
	@Column(name = "REDIRECT_URIS", nullable = false, columnDefinition = "TEXT")
	private String redirectUris;

	/** 공백 구분 */
	@Column(name = "SCOPES", length = 255, nullable = false)
	private String scopes;

	public List<String> redirectUriList() {
		return Arrays.asList(redirectUris.split(" "));
	}
}
