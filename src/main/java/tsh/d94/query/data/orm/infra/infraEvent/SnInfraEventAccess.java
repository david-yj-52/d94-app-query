package tsh.d94.app.server.data.orm.infra.infraEvent;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import tsh.d94.app.server.apService.infra.InfraDtos.Event;

/**
 * SN_INFRA_EVENT (JdbcClient 전용). 타임라인은 OCCURRED_AT 순, "마지막 상태"는 넣은 순서(ID) —
 * OFFLINE_TIMEOUT 은 끊긴 시점(과거)으로 찍혀서 시각 순으로는 마지막이 아닐 수 있다.
 */
@Service
@RequiredArgsConstructor
public class SnInfraEventAccess {

	private static final String LAST_TYPE = "(SELECT e.EVENT_TYPE FROM SN_INFRA_EVENT e WHERE e.NODE_ID=n.ID "
		+ "ORDER BY e.ID DESC LIMIT 1)";

	private final JdbcClient jdbc;

	/** OCCURRED_AT 이 null 이면 now() */
	public void insert(long nodeId, Event e) {
		jdbc.sql("INSERT INTO SN_INFRA_EVENT (NODE_ID, EVENT_TYPE, MODULE_NAME, DETAIL_JSON, OCCURRED_AT) "
				+ "VALUES (?, ?, ?, ?, COALESCE(?, now()))")
			.params(nodeId, e.eventType(), e.moduleName(), e.detailJson(), e.occurredAt()).update();
	}

	public String lastType(long nodeId) {
		return jdbc.sql("SELECT EVENT_TYPE FROM SN_INFRA_EVENT WHERE NODE_ID=? ORDER BY ID DESC LIMIT 1")
			.param(nodeId).query(String.class).optional().orElse(null);
	}

	public List<Event> recent(long nodeId, int limit) {
		return jdbc.sql("SELECT ID, NODE_ID, EVENT_TYPE, MODULE_NAME, DETAIL_JSON, OCCURRED_AT FROM SN_INFRA_EVENT "
				+ "WHERE NODE_ID=? ORDER BY OCCURRED_AT DESC, ID DESC LIMIT ?")
			.params(nodeId, limit).query(Event.class).list();
	}

	/**
	 * 스케줄러용(tenant 무관): 보고가 windowSec 넘게 끊긴 ACTIVE 노드에 OFFLINE_TIMEOUT 1건.
	 * 마지막 이벤트가 이미 OFFLINE_* 면 건너뛴다. 시각은 끊긴 시점(LAST_SEEN_AT + window).
	 * SERVERLESS(Vercel 동기화 5분 주기)는 창보다 주기가 길어 제외.
	 * ponytail: 적재와 같은 순간 겹치면 OFFLINE_TIMEOUT 뒤 다음 적재(≤60초)에 ONLINE 이 붙어 스스로 복구된다 — 행 잠금은 생략.
	 */
	public int insertTimeouts(long windowSec) {
		return jdbc.sql("INSERT INTO SN_INFRA_EVENT (NODE_ID, EVENT_TYPE, OCCURRED_AT) "
				+ "SELECT n.ID, 'OFFLINE_TIMEOUT', n.LAST_SEEN_AT + make_interval(secs => :w) FROM SN_INFRA_NODE n "
				+ "WHERE n.STATUS='ACTIVE' AND n.NODE_TYPE<>'SERVERLESS' "
				+ "AND n.LAST_SEEN_AT < now() - make_interval(secs => :w) "
				+ "AND COALESCE(" + LAST_TYPE + ", 'ONLINE') NOT LIKE 'OFFLINE%'")
			.param("w", windowSec).update();
	}

	public int purgeOlderThanDays(int days) {
		return jdbc.sql("DELETE FROM SN_INFRA_EVENT WHERE OCCURRED_AT < now() - make_interval(days => ?)")
			.param(days).update();
	}
}
