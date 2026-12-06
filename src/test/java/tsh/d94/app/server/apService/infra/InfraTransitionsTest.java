package tsh.d94.app.server.apService.infra;

import static org.assertj.core.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import tsh.d94.app.server.apService.infra.InfraDtos.Event;

/** 적재 한 번 → 남길 이벤트(정상 주기는 0건). */
class InfraTransitionsTest {

	private final ObjectMapper om = new ObjectMapper();

	private JsonNode j(String s) throws Exception {
		return om.readTree(s);
	}

	private static List<String> types(List<Event> es) {
		return es.stream().map(e -> e.eventType() + (e.moduleName() == null ? "" : ":" + e.moduleName())).toList();
	}

	@Test
	void steadyStateMakesNothing() throws Exception {
		JsonNode x = j("{\"reset_reason\":3,\"modules\":{\"pump1\":{\"ok\":true}}}");
		assertThat(InfraService.transitions("ONLINE", false, 100L, x, 160L, x)).isEmpty();
		assertThat(InfraService.transitions(null, false, 100L, null, 160L, null)).isEmpty(); // 이벤트 이력 없는 기존 노드
	}

	@Test
	void onlineOnFirstSeenOrAfterOffline() {
		assertThat(types(InfraService.transitions(null, true, null, null, 5L, null))).containsExactly("ONLINE");
		assertThat(types(InfraService.transitions("OFFLINE_LWT", false, 100L, null, 160L, null))).containsExactly("ONLINE");
		assertThat(types(InfraService.transitions("OFFLINE_TIMEOUT", false, 100L, null, 160L, null))).containsExactly("ONLINE");
	}

	@Test
	void rebootOnlyWhenUptimeDrops() throws Exception {
		List<Event> es = InfraService.transitions("OFFLINE_LWT", false, 5000L, null, 3L, j("{\"reset_reason\":4}"));
		assertThat(types(es)).containsExactly("ONLINE", "REBOOT");
		assertThat(es.get(1).detailJson()).contains("\"resetReason\":4").contains("\"prevUptimeSec\":5000");
		// rst 가 1 이 아니어도 uptime 이 늘면 REBOOT 아님(부팅 내내 같은 값)
		assertThat(InfraService.transitions("ONLINE", false, 10L, null, 70L, j("{\"reset_reason\":4}"))).isEmpty();
	}

	@Test
	void moduleErrorRecoveredAndMissing() throws Exception {
		JsonNode ok = j("{\"modules\":{\"pump1\":{\"ok\":true},\"soil\":{\"ok\":true}}}");
		JsonNode bad = j("{\"modules\":{\"pump1\":{\"ok\":false,\"err\":\"driver\"},\"soil\":{\"ok\":true}}}");
		List<Event> err = InfraService.transitions("ONLINE", false, 1L, ok, 2L, bad);
		assertThat(types(err)).containsExactly("MODULE_ERROR:pump1");
		assertThat(err.get(0).detailJson()).contains("driver");
		assertThat(types(InfraService.transitions("ONLINE", false, 1L, bad, 2L, ok))).containsExactly("MODULE_RECOVERED:pump1");
		assertThat(types(InfraService.transitions("ONLINE", false, 1L, ok, 2L, j("{\"modules\":{\"pump1\":{\"ok\":true}}}"))))
			.containsExactly("MODULE_ERROR:soil");
		// 직전 스냅샷 없음: 처음부터 고장인 모듈만
		assertThat(types(InfraService.transitions("ONLINE", false, null, null, 2L, bad))).containsExactly("MODULE_ERROR:pump1");
		// modules 를 안 보내면 비교 안 함
		assertThat(InfraService.transitions("ONLINE", false, 1L, ok, 2L, j("{}"))).isEmpty();
	}
}
