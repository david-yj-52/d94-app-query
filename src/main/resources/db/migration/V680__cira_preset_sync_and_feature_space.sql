-- V680: 프리셋 버전 추적(선택적 반영) · 공통 Feature ↔ 작업 공간(팀) N:M 매핑
-- 설계: d94-note docs/superpowers/specs/2026-12-05-cira-feature-team-mapping-and-preset-sync-design.md

-- ── 프리셋 버전: 상태·보드 유형·필드 세트가 바뀔 때마다 +1. 공간은 마지막으로 반영한 버전을 기억한다 ──
ALTER TABLE SN_CIRA_PROJECT_TYPE ADD COLUMN IF NOT EXISTS PRESET_VER INT NOT NULL DEFAULT 1;
ALTER TABLE SN_CIRA_SPACE ADD COLUMN IF NOT EXISTS APPLIED_PRESET_VER INT;
-- 반영 시점의 프리셋 항목 키 ["status:To Do", "field:sys:priority", ...]. 반영할 것 = 지금 프리셋 − 이 목록
-- (공간이 지운 상태·필드가 다시 붙지 않게). 기존 공간은 지금 프리셋으로 채운다 = 이후 변경분만 반영 대상
ALTER TABLE SN_CIRA_SPACE ADD COLUMN IF NOT EXISTS APPLIED_PRESET_KEYS TEXT; -- JSON 배열 문자열
UPDATE SN_CIRA_SPACE s
SET APPLIED_PRESET_VER  = t.PRESET_VER,
    APPLIED_PRESET_KEYS = (
        SELECT COALESCE(jsonb_agg(k), '[]'::jsonb)::text
        FROM (SELECT 'status:' || (e ->> 'name') AS k
              FROM jsonb_array_elements(COALESCE(t.STATUSES,
                   '[{"name":"To Do"},{"name":"In Progress"},{"name":"In Review"},{"name":"Done"}]'::jsonb)) e
              UNION ALL
              SELECT 'field:' || f.FIELD_KEY FROM SN_CIRA_PROJECT_TYPE_FIELD f WHERE f.PROJECT_TYPE_ID = t.OBJ_ID) x)
FROM SN_CIRA_PROJECT_TYPE t
WHERE s.PRESET_TYPE_ID = t.OBJ_ID AND s.APPLIED_PRESET_VER IS NULL;

-- ── 공통 Feature ↔ 작업 공간 매핑 (UNIT Feature 는 SPACE_ID 로 충분해 넣지 않는다) ──
-- ponytail: LEAD_USER_ID·SORT_ORD 없음 — 쓰는 화면이 생기면 컬럼 추가
CREATE TABLE IF NOT EXISTS SN_CIRA_FEATURE_SPACE
(
    OBJ_ID     VARCHAR(100) NOT NULL DEFAULT gen_random_uuid()::text,
    PROJECT_ID VARCHAR(100) NOT NULL,
    FEATURE_ID VARCHAR(100) NOT NULL, -- SN_CIRA_ISSUE.OBJ_ID (FEATURE_SCOPE = COMMON)
    SPACE_ID   VARCHAR(100) NOT NULL, -- SN_CIRA_SPACE.OBJ_ID
    CREATED_AT TIMESTAMP    NOT NULL DEFAULT now(),
    CREATED_BY VARCHAR(255),
    CONSTRAINT pk_ciraFeatureSpace PRIMARY KEY (OBJ_ID),
    CONSTRAINT uk_ciraFeatureSpace_01 UNIQUE (FEATURE_ID, SPACE_ID)
);
CREATE INDEX IF NOT EXISTS idx_ciraFeatureSpace_space ON SN_CIRA_FEATURE_SPACE (PROJECT_ID, SPACE_ID);

-- 백필 1: 공통 Feature 아래 단위 Feature 가 있는 공간
-- 백필 2: 공통 Feature 에 직접 연결된 Task 가 있는 공간 (Task 연결 시 자동 매핑 규칙과 같다)
INSERT INTO SN_CIRA_FEATURE_SPACE (PROJECT_ID, FEATURE_ID, SPACE_ID, CREATED_BY)
SELECT DISTINCT c.PROJECT_ID, c.OBJ_ID, i.SPACE_ID, 'V680'
FROM SN_CIRA_ISSUE c
         JOIN SN_CIRA_ISSUE i ON i.FEATURE_ID = c.OBJ_ID
WHERE c.FEATURE_SCOPE = 'COMMON' AND i.SPACE_ID IS NOT NULL
ON CONFLICT (FEATURE_ID, SPACE_ID) DO NOTHING;
