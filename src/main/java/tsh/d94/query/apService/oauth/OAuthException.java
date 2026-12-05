package tsh.d94.app.server.apService.oauth;

import lombok.Getter;

/** OAuth 표준 오류(RFC 6749 §5.2, RFC 7591 §3.2.2) 또는 소셜 로그인 오류 코드. 컨트롤러가 status 로 응답한다 */
@Getter
public class OAuthException extends RuntimeException {

	private final int status;
	private final String error;
	/** 소셜 연계 확인용 단기 토큰 등 응답에 실을 값 (없으면 null) */
	private final transient Object data;

	public OAuthException(int status, String error, String description) {
		this(status, error, description, null);
	}

	public OAuthException(int status, String error, String description, Object data) {
		super(description);
		this.status = status;
		this.error = error;
		this.data = data;
	}
}
