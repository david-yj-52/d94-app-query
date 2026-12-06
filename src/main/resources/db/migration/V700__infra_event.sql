-- =============================================================
-- infra 장애·상태 전이 이력 (INSERT ONLY). 정상 주기 데이터는 SN_INFRA_METRIC_SNAPSHOT 에 있고,
-- 여기는 바뀌는 순간만 남긴다: ONLINE | OFFLINE_LWT | OFFLINE_TIMEOUT | REBOOT | MODULE_ERROR | MODULE_RECOVERED
-- 노드의 마지막 이벤트가 OFFLINE_* 이면 "꺼짐" 상태로 본다(InfraService).
-- =============================================================

CREATE TABLE IF NOT EXISTS SN_INFRA_EVENT
(
    ID          BIGSERIAL PRIMARY KEY,
    NODE_ID     BIGINT      NOT NULL REFERENCES SN_INFRA_NODE (ID) ON DELETE CASCADE,
    EVENT_TYPE  VARCHAR(30) NOT NULL,
    MODULE_NAME VARCHAR(100),
    DETAIL_JSON TEXT,
    OCCURRED_AT TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_infraEvent_node_at ON SN_INFRA_EVENT (NODE_ID, OCCURRED_AT DESC);
CREATE INDEX IF NOT EXISTS ix_infraEvent_at ON SN_INFRA_EVENT (OCCURRED_AT);
