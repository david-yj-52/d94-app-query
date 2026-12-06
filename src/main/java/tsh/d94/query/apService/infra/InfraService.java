package tsh.d94.app.server.apService.infra;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tsh.d94.app.server.apService.infra.InfraDtos.Event;
import tsh.d94.app.server.apService.infra.InfraDtos.IngestRequest;
import tsh.d94.app.server.apService.infra.InfraDtos.Metric;
import tsh.d94.app.server.apService.infra.InfraDtos.Node;
import tsh.d94.app.server.apService.infra.InfraDtos.NodeDetail;
import tsh.d94.app.server.apService.infra.InfraDtos.NodeSummary;
import tsh.d94.app.server.apService.infra.InfraDtos.Proc;
import tsh.d94.app.server.apService.infra.InfraDtos.Svc;
import tsh.d94.app.server.data.orm.infra.infraEvent.SnInfraEventAccess;
import tsh.d94.app.server.data.orm.infra.infraMetric.SnInfraMetricAccess;
import tsh.d94.app.server.data.orm.infra.infraNode.SnInfraNodeAccess;
import tsh.d94.lib.core.data.orm.common.tenant.TenantContext;

/**
 * 테넌트 공용 인프라 노드·서비스·메트릭. 권한(ADMIN)은 컨트롤러가 본다.
 * 메트릭이 없는 노드(PLANNED 등)도 목록에 나온다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InfraService {

	static final Duration ONLINE_WINDOW = Duration.ofMinutes(3);
	static final int RETENTION_DAYS = 7;
	static final int EVENT_RETENTION_DAYS = 180;
	private static final int MAX_PROCESSES = 60; // ponytail: 에이전트는 상위 15 + 컨테이너 전부, 폭주 방어용 상한
	private static final int MAX_EXTRA_CHARS = 8000;

	private static final Set<String> NODE_TYPES = Set.of("HOME_PC", "CLOUD_VM", "EDGE_GPU", "MCU", "SERVERLESS");
	private static final Set<String> LOCATIONS = Set.of("HOME_LAN", "OCI", "VERCEL");
	private static final Set<String> STATUSES = Set.of("ACTIVE", "PLANNED", "MAINTENANCE");
	private static final Set<String> KINDS = Set.of("DOCKER", "SYSTEMD", "FIRMWARE", "HOSTED");
	private static final Set<String> PROC_TYPES = Set.of("PROCESS", "CONTAINER");

	/** range → (조회 초, 버킷 초) */
	private static final Map<String, long[]> RANGES = Map.of(
		"1h", new long[] {3600, 60},
		"6h", new long[] {6 * 3600, 300},
		"24h", new long[] {24 * 3600, 900},
		"7d", new long[] {7 * 24 * 3600, 3600});

	private final SnInfraNodeAccess nodes;
	private final SnInfraMetricAccess metrics;
	private final SnInfraEventAccess events;
	private final ObjectMapper om;

	public List<NodeSummary> list() {
		return nodes.list(TenantContext.get()).stream().map(this::summary).toList();
	}

	public NodeDetail detail(String nodeKey) {
		Node n = node(nodeKey);
		NodeSummary s = summary(n);
		List<Proc> procs = s.latest() == null ? List.of() : metrics.processes(s.latest().id());
		return new NodeDetail(s, nodes.services(n.id()), procs);
	}

	public List<Metric> series(String nodeKey, String range) {
		long[] r = RANGES.get(range == null ? "1h" : range);
		if (r == null) {
			throw bad("range 는 1h·6h·24h·7d 중 하나입니다.");
		}
		return metrics.series(node(nodeKey).id(), r[0], r[1]);
	}

	/** 단절·리셋·부품 이상 타임라인, 최신순 */
	public List<Event> events(String nodeKey, Integer limit) {
		return events.recent(node(nodeKey).id(), limit == null ? 100 : Math.max(1, Math.min(limit, 500)));
	}

	@Transactional
	public NodeSummary create(Node req) {
		String tenant = TenantContext.get();
		validate(req, true);
		if (nodes.find(tenant, req.nodeKey()).isPresent()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 키의 노드가 이미 있습니다: " + req.nodeKey());
		}
		nodes.insert(tenant, withDefaults(req));
		return summary(node(req.nodeKey()));
	}

	@Transactional
	public NodeSummary update(String nodeKey, Node req) {
		validate(req, false);
		if (nodes.update(TenantContext.get(), nodeKey, withDefaults(req)) == 0) {
			throw notFound();
		}
		return summary(node(nodeKey));
	}

	@Transactional
	public void delete(String nodeKey) {
		if (nodes.delete(TenantContext.get(), nodeKey) == 0) {
			throw notFound();
		}
	}

	@Transactional
	public Svc createService(String nodeKey, Svc req) {
		long nodeId = node(nodeKey).id();
		validate(req);
		long id = nodes.insertService(nodeId, req);
		return service(nodeId, id);
	}

	@Transactional
	public Svc updateService(String nodeKey, long id, Svc req) {
		long nodeId = node(nodeKey).id();
		validate(req);
		if (nodes.updateService(nodeId, id, req) == 0) {
			throw notFound();
		}
		return service(nodeId, id);
	}

	@Transactional
	public void deleteService(String nodeKey, long id) {
		if (nodes.deleteService(node(nodeKey).id(), id) == 0) {
			throw notFound();
		}
	}

	/**
	 * 에이전트·MQTT 브리지·Vercel 동기화의 적재. 처음 보는 nodeKey 는 노드를 만든다
	 * (이름·유형·위치는 본문 값, 없으면 키·HOME_PC·HOME_LAN) — 장비마다 웹에서 먼저 등록하지 않아도 되게.
	 */
	@Transactional
	public void ingest(String nodeKey, IngestRequest req) {
		String tenant = TenantContext.get();
		Node n = nodes.find(tenant, nodeKey).orElseGet(() -> {
			Node created = withDefaults(new Node(null, nodeKey, req.name(), req.nodeType(), req.location(), null,
				null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
			validate(created, true);
			nodes.insert(tenant, created);
			log.info("[infra] new node registered by ingest: {}", nodeKey);
			return node(nodeKey);
		});
		String extra = req.extra() == null || req.extra().isNull() ? null : req.extra().toString();
		if (extra != null && extra.length() > MAX_EXTRA_CHARS) {
			throw bad("extra 가 너무 큽니다.");
		}
		Metric prev = metrics.latest(n.id()).orElse(null);
		for (Event e : transitions(events.lastType(n.id()), n.lastSeenAt() == null,
			prev == null ? null : prev.uptimeSec(), prev == null ? null : parse(prev.extraJson()),
			req.uptimeSec(), req.extra())) {
			events.insert(n.id(), e);
		}
		long snapshotId = metrics.insert(n.id(), req, extra);
		List<Proc> procs = req.processes() == null ? List.of() : req.processes().stream()
			.filter(p -> p.procName() != null && !p.procName().isBlank())
			.limit(MAX_PROCESSES)
			.map(p -> new Proc(p.pid(), cut(p.procName(), 200),
				PROC_TYPES.contains(p.procType()) ? p.procType() : "PROCESS",
				p.memRssMb(), p.memPct(), p.cpuPct(), cut(p.commandLine(), 500)))
			.toList();
		metrics.insertProcesses(snapshotId, n.id(), procs);
		nodes.touch(n.id(), req.specs());
	}

	/** MQTT LWT(브로커가 대신 보낸 "offline"). 이미 꺼짐이면 무시 — 브리지 재시작 때 retained 가 다시 와도 중복 없음 */
	@Transactional
	public void offline(String nodeKey) {
		Node n = node(nodeKey);
		if (!isOffline(events.lastType(n.id()))) {
			events.insert(n.id(), new Event(null, null, "OFFLINE_LWT", null, null, null));
		}
	}

	/** 30초마다: 보고가 ONLINE_WINDOW 넘게 끊긴 노드에 OFFLINE_TIMEOUT (tenant 무관 SQL 한 번) */
	@Scheduled(fixedDelay = 30_000, initialDelay = 60_000)
	public void markTimeouts() {
		int n = events.insertTimeouts(ONLINE_WINDOW.toSeconds());
		if (n > 0) {
			log.info("[infra] {} node(s) went offline (no report for {})", n, ONLINE_WINDOW);
		}
	}

	/** 매일 04:10 서버 시각, 7일 지난 원시 스냅샷·180일 지난 이벤트 삭제 */
	@Scheduled(cron = "0 10 4 * * *")
	public void purge() {
		int n = metrics.purgeOlderThanDays(RETENTION_DAYS);
		int e = events.purgeOlderThanDays(EVENT_RETENTION_DAYS);
		log.info("[infra] purged {} metric snapshots older than {} days, {} events older than {} days", n,
			RETENTION_DAYS, e, EVENT_RETENTION_DAYS);
	}

	/**
	 * 직전 상태 → 이번 적재로 남길 이벤트. 정상 주기 데이터는 아무것도 안 만든다.
	 * - ONLINE: 처음 보고했거나 마지막 이벤트가 OFFLINE_*
	 * - REBOOT: uptime 이 줄었을 때만(rst 는 부팅 내내 같은 값이라 판단에 쓰지 않고 기록만 — extra.reset_reason)
	 * - MODULE_ERROR / MODULE_RECOVERED: extra.modules.{이름}.ok 가 바뀔 때, 직전에 있던 모듈이 사라지면 ERROR.
	 *   ok 가 없으면 정상으로 본다. modules 를 안 보내는 노드(에이전트·옛 펌웨어)는 비교하지 않는다.
	 */
	static List<Event> transitions(String lastType, boolean firstSeen, Long prevUptime, JsonNode prevExtra,
		Long uptime, JsonNode extra) {
		List<Event> out = new ArrayList<>();
		if (firstSeen || isOffline(lastType)) {
			out.add(event("ONLINE", null, null));
		}
		if (prevUptime != null && uptime != null && uptime < prevUptime) {
			ObjectNode d = JsonNodeFactory.instance.objectNode().put("prevUptimeSec", prevUptime).put("uptimeSec", uptime);
			if (extra != null && extra.hasNonNull("reset_reason")) {
				d.set("resetReason", extra.get("reset_reason"));
			}
			out.add(event("REBOOT", null, d.toString()));
		}
		JsonNode now = extra == null ? null : extra.get("modules");
		if (now == null || !now.isObject()) {
			return out;
		}
		JsonNode before = prevExtra == null ? null : prevExtra.get("modules");
		boolean hadModules = before != null && before.isObject();
		if (hadModules) {
			before.fieldNames().forEachRemaining(name -> {
				if (!now.has(name) && moduleOk(before.get(name))) {
					out.add(event("MODULE_ERROR", name, "{\"missing\":true}"));
				}
			});
		}
		// ponytail: 직전에 없던 모듈은 정상이었다고 친다 — 사라졌다 돌아온 모듈의 RECOVERED 는 안 남는다
		now.fields().forEachRemaining(m -> {
			boolean was = !hadModules || !before.has(m.getKey()) || moduleOk(before.get(m.getKey()));
			boolean ok = moduleOk(m.getValue());
			if (was != ok) {
				out.add(event(ok ? "MODULE_RECOVERED" : "MODULE_ERROR", m.getKey(), m.getValue().toString()));
			}
		});
		return out;
	}

	static boolean isOffline(String eventType) {
		return eventType != null && eventType.startsWith("OFFLINE");
	}

	private static boolean moduleOk(JsonNode m) {
		return m == null || m.path("ok").asBoolean(true);
	}

	private static Event event(String type, String module, String detail) {
		return new Event(null, null, type, cut(module, 100), detail, null);
	}

	private JsonNode parse(String json) {
		try {
			return json == null ? null : om.readTree(json);
		} catch (Exception e) {
			return null; // 옛 스냅샷이 깨져 있어도 적재는 막지 않는다
		}
	}

	// ---------------------------------------------------------------- 내부

	NodeSummary summary(Node n) {
		Metric m = metrics.latest(n.id()).orElse(null);
		// ponytail: 노드마다 이벤트 1쿼리(N+1) — 노드 수십 대까지는 문제없음
		boolean online = isOnline(n.lastSeenAt(), OffsetDateTime.now()) && !isOffline(events.lastType(n.id()));
		return new NodeSummary(n, m, online, memFree(n, m), gpuFree(n, m));
	}

	static boolean isOnline(OffsetDateTime lastSeen, OffsetDateTime now) {
		return lastSeen != null && Duration.between(lastSeen, now).compareTo(ONLINE_WINDOW) <= 0;
	}

	/** 유휴 메모리: 보고된 available 이 있으면 그것, 없으면 총량 - 사용량 */
	static Integer memFree(Node n, Metric m) {
		if (m == null) {
			return null;
		}
		if (m.memAvailableMb() != null) {
			return m.memAvailableMb();
		}
		return n.memoryTotalMb() != null && m.memUsedMb() != null ? Math.max(0, n.memoryTotalMb() - m.memUsedMb()) : null;
	}

	static Integer gpuFree(Node n, Metric m) {
		return m != null && n.gpuMemoryMb() != null && m.gpuMemUsedMb() != null
			? Math.max(0, n.gpuMemoryMb() - m.gpuMemUsedMb()) : null;
	}

	private Node node(String nodeKey) {
		return nodes.find(TenantContext.get(), nodeKey).orElseThrow(InfraService::notFound);
	}

	private Svc service(long nodeId, long id) {
		return nodes.services(nodeId).stream().filter(s -> s.id() == id).findFirst().orElseThrow(InfraService::notFound);
	}

	private static Node withDefaults(Node r) {
		return new Node(r.id(), r.nodeKey(), blank(r.name()) ? r.nodeKey() : r.name(),
			blank(r.nodeType()) ? "HOME_PC" : r.nodeType(), blank(r.location()) ? "HOME_LAN" : r.location(),
			blank(r.status()) ? "ACTIVE" : r.status(), r.osInfo(), r.cpuModel(), r.cpuCores(), r.memoryTotalMb(),
			r.gpuModel(), r.gpuMemoryMb(), r.diskTotalGb(), r.specsExtraJson(), r.hostLabel(), r.sshAlias(), r.sshUser(),
			r.sshPort(), r.sshKeyHint(), r.accessNotes(), null, null, null);
	}

	private static void validate(Node r, boolean checkKey) {
		if (checkKey && (r.nodeKey() == null || !r.nodeKey().matches("[a-z0-9][a-z0-9-]{0,49}"))) {
			throw bad("nodeKey 는 소문자·숫자·- 로 50자 이내입니다.");
		}
		check(r.nodeType(), NODE_TYPES, "nodeType");
		check(r.location(), LOCATIONS, "location");
		check(r.status(), STATUSES, "status");
		if (r.sshKeyHint() != null && r.sshKeyHint().contains("PRIVATE KEY")) {
			throw bad("개인키 원문은 저장하지 않습니다. 키 파일 경로만 적어 주세요.");
		}
	}

	private static void validate(Svc s) {
		if (blank(s.name())) {
			throw bad("서비스 이름이 필요합니다.");
		}
		if (s.kind() == null || !KINDS.contains(s.kind())) {
			throw bad("kind 는 " + KINDS + " 중 하나입니다.");
		}
	}

	private static void check(String v, Set<String> allowed, String field) {
		if (!blank(v) && !allowed.contains(v)) {
			throw bad(field + " 는 " + allowed + " 중 하나입니다.");
		}
	}

	private static boolean blank(String s) {
		return s == null || s.isBlank();
	}

	private static String cut(String s, int max) {
		return s == null || s.length() <= max ? s : s.substring(0, max);
	}

	private static ResponseStatusException bad(String msg) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
	}

	private static ResponseStatusException notFound() {
		return new ResponseStatusException(HttpStatus.NOT_FOUND, "존재하지 않습니다.");
	}
}
