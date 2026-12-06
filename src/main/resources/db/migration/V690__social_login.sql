-- =============================================================
-- 소셜 로그인(Google·GitHub) · 계정 연계
-- 설계: DOCS "D94 외부 AI용 OAuth 2.1 인가 서버 및 소셜 로그인 · 계정 연계 설계" rev.3
-- =============================================================

-- 소셜 전용 가입자는 비밀번호가 없다 (lib-core CustomUserDetailsService 가 "" 로 처리)
ALTER TABLE GS_USER ALTER COLUMN PWD_HASH DROP NOT NULL;

CREATE TABLE IF NOT EXISTS GS_USER_OAUTH
(
    OBJ_ID           VARCHAR(100) NOT NULL,
    USER_ID          VARCHAR(100) NOT NULL,
    PROVIDER         VARCHAR(30)  NOT NULL,
    PROVIDER_USER_ID VARCHAR(255) NOT NULL,
    PROVIDER_EMAIL   VARCHAR(255),
    -- BaseModel
    SRV_ID           VARCHAR(50)  NOT NULL,
    TENANT           VARCHAR(50)  NOT NULL,
    TRACE_ID         VARCHAR(100) NOT NULL,
    USE_STAT_CD      VARCHAR(40)  NOT NULL DEFAULT 'Usable',
    EVNT_NM          VARCHAR(100) NOT NULL,
    PREV_EVNT_NM     VARCHAR(100) NOT NULL,
    ACT_CD           VARCHAR(255),
    ACT_CM           VARCHAR(255),
    CREATED_BY       VARCHAR(40),
    CREATED_AT       TIMESTAMP    NOT NULL DEFAULT NOW(),
    MODIFIED_BY      VARCHAR(40),
    MODIFIED_AT      TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT PK_GS_USER_OAUTH PRIMARY KEY (OBJ_ID),
    CONSTRAINT uk_gs_user_oauth_01 UNIQUE (PROVIDER, PROVIDER_USER_ID),
    CONSTRAINT uk_gs_user_oauth_02 UNIQUE (USER_ID, PROVIDER),
    CONSTRAINT fk_gs_user_oauth_01 FOREIGN KEY (USER_ID) REFERENCES GS_USER (OBJ_ID)
);

COMMENT ON TABLE GS_USER_OAUTH IS '사용자-소셜 계정 연계. 해제는 행 삭제';
COMMENT ON COLUMN GS_USER_OAUTH.PROVIDER IS 'GOOGLE | GITHUB';
