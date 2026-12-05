package tsh.d94.app.server.apService.cira;

import static org.assertj.core.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

import tsh.d94.app.server.apService.cira.DashboardService.OverviewCell;
import tsh.d94.app.server.apService.cira.DashboardService.ProjectOverview;
import tsh.d94.app.server.apService.cira.dto.CiraFieldDto.PresetStatus;
import tsh.d94.app.server.apService.cira.dto.CiraFieldDto.SaveType;
import tsh.d94.app.server.apService.cira.dto.CiraFieldDto.TypeField;
import tsh.d94.app.server.apService.cira.dto.CreateIssueRequest;
import tsh.d94.app.server.apService.cira.dto.IssueResponse;
import tsh.d94.app.server.apService.cira.dto.ProjectResponse;
import tsh.d94.app.server.apService.cira.dto.SpaceDto.PresetSyncResult;
import tsh.d94.app.server.apService.cira.dto.SpaceDto.SaveSpace;
import tsh.d94.app.server.apService.cira.dto.SpaceDto.Space;
import tsh.d94.app.server.support.CiraFixtures;
import tsh.d94.app.server.support.IntegrationTest;
import tsh.d94.app.server.support.TestContexts;
import tsh.d94.lib.core.data.orm.usersAndPermissions.gsUser.GsUserModel;

/** V680: 프리셋 버전 감지·선택적 반영 · 공통 Feature ↔ 팀 매핑 · 프로젝트 종합 뷰 */
@IntegrationTest
class CiraFeatureSpaceIT {

	@Autowired CiraFixtures fixtures;
	@Autowired SpaceService spaces;
	@Autowired IssueService issues;
	@Autowired CiraFieldService fields;
	@Autowired DashboardService dashboard;
	@Autowired JdbcTemplate jdbc;

	private String adminEmail;
	private GsUserModel dev;
	private ProjectResponse project;

	@BeforeEach
	void setUp() {
		adminEmail = CiraFixtures.uniqueEmail("fsadmin");
		TestContexts.login(adminEmail);
		fixtures.user(adminEmail);
		dev = fixtures.user(CiraFixtures.uniqueEmail("fsdev"));
		project = fixtures.project("KANBAN");
		fixtures.member(project.getId(), dev);
	}

	@AfterEach
	void tearDown() {
		TestContexts.clear();
	}

	@Test
	void presetSync_addsOnlyNewItems_keepsSpaceCustomization() {
		String name = "PS-" + java.util.UUID.randomUUID().toString().substring(0, 6);
		var preset = fields.createType(new SaveType(name, null, "KANBAN",
			List.of(new PresetStatus("To Do", "TODO"), new PresetStatus("Doing", "IN_PROGRESS"), new PresetStatus("Done", "DONE"))));
		Space sp = spaces.create(project.getId(), new SaveSpace("HW", null, null, preset.id(), dev.getObjId(), null));
		assertThat(sp.hasPresetUpdate()).isFalse();
		assertThat(sp.presetName()).isEqualTo(name);

		// 같은 값으로 저장하면 버전 그대로
		fields.updateType(preset.id(), new SaveType(name, null, "KANBAN",
			List.of(new PresetStatus("To Do", "TODO"), new PresetStatus("Doing", "IN_PROGRESS"), new PresetStatus("Done", "DONE"))));
		assertThat(spaces.get(sp.id()).hasPresetUpdate()).isFalse();

		// 공간이 Doing 을 지운 뒤 프리셋에 Review·마감일 추가 → 반영하면 새 것만, Doing 은 되살리지 않는다
		jdbc.update("update SN_CIRA_ISSUE_STATUS set USE_STAT_CD='Delete' where SPACE_ID=? and STATUS_NM='Doing'", sp.id());
		fields.updateType(preset.id(), new SaveType(name, null, null, List.of(new PresetStatus("To Do", "TODO"),
			new PresetStatus("Doing", "IN_PROGRESS"), new PresetStatus("Review", "IN_PROGRESS"), new PresetStatus("Done", "DONE"))));
		fields.replaceTypeFields(preset.id(), List.of(new TypeField("sys:dueDate", true)));
		Space stale = spaces.get(sp.id());
		assertThat(stale.hasPresetUpdate()).isTrue();
		assertThat(stale.presetVersion()).isGreaterThan(stale.appliedPresetVersion());

		TestContexts.login(dev.getEmail()); // 공간 관리자
		PresetSyncResult r = spaces.syncPreset(sp.id());
		assertThat(r.addedStatuses()).containsExactly("Review");
		assertThat(r.addedFields()).isEqualTo(1);
		assertThat(r.space().hasPresetUpdate()).isFalse();
		String review = jdbc.queryForObject("select OBJ_ID from SN_CIRA_ISSUE_STATUS where SPACE_ID=? and STATUS_NM='Review'",
			String.class, sp.id());
		assertThat(jdbc.queryForObject("select count(*) from SN_CIRA_ISSUE_TRANSITION where SPACE_ID=? and (FROM_STATUS_ID=? or TO_STATUS_ID=?)",
			Integer.class, sp.id(), review, review)).isEqualTo(2); // To Do(바로 앞, Doing 은 지워짐) ↔ Review
		assertThat(jdbc.queryForObject("select count(*) from SN_CIRA_BOARD_COLUMN where STATUS_ID=?", Integer.class, review)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from SN_CIRA_PROJECT_FIELD where SPACE_ID=? and FIELD_KEY='sys:dueDate'",
			Integer.class, sp.id())).isEqualTo(1);
		assertThat(spaces.syncPreset(sp.id()).addedStatuses()).isEmpty(); // 두 번 해도 그대로

		TestContexts.login(adminEmail);
		fields.deleteType(preset.id());
		assertThat(spaces.get(sp.id()).presetName()).isEqualTo(SpaceService.PRESET_DELETED);
		assertThat(spaces.get(sp.id()).hasPresetUpdate()).isFalse();
	}

	@Test
	void featureSpaces_autoJoin_filter_overview() {
		String feature = fixtures.issueType("Feature");
		Space general = spaces.list(project.getId()).get(0);
		Space hw = spaces.create(project.getId(), new SaveSpace("HW", null, null, null, dev.getObjId(), null));
		Space sw = spaces.create(project.getId(), new SaveSpace("SW", null, null, null, null, null));

		IssueResponse common = issues.createIssue(project.getId(), CreateIssueRequest.builder()
			.title("원격 펌프").issueTypeId(feature).featureScope("COMMON").spaceIds(List.of(hw.id())).build());
		assertThatThrownBy(() -> issues.createIssue(project.getId(), CreateIssueRequest.builder()
			.title("x").issueTypeId(feature).spaceIds(List.of(hw.id())).build())).isInstanceOf(IllegalArgumentException.class);

		// 팀 필터: 참여한 팀에만 공통 Feature 가 보인다
		assertThat(issues.getFeatureTree(project.getId(), hw.id())).extracting(n -> n.feature().getId()).containsExactly(common.getId());
		assertThat(issues.getFeatureTree(project.getId(), sw.id())).isEmpty();

		// SW 단위 Feature 가 공통에 연결 → SW 자동 참여. 그 아래 Task 는 종합 뷰에서 공통 행으로 합산
		IssueResponse swUnit = issues.createIssue(project.getId(), CreateIssueRequest.builder()
			.title("MQTT API").issueTypeId(feature).spaceId(sw.id()).featureId(common.getId()).build());
		issues.createIssue(project.getId(), CreateIssueRequest.builder().title("t1").spaceId(sw.id()).featureId(swUnit.getId()).build());
		issues.createIssue(project.getId(), CreateIssueRequest.builder().title("t2").spaceId(hw.id()).featureId(common.getId()).build());
		issues.createIssue(project.getId(), CreateIssueRequest.builder().title("미지정").spaceId(general.id()).build());
		assertThat(issues.getFeatureTree(project.getId(), null).get(0).spaceIds()).containsExactlyInAnyOrder(hw.id(), sw.id());

		ProjectOverview ov = dashboard.getProjectOverview(project.getId());
		assertThat(ov.spaces()).hasSize(3);
		assertThat(ov.features()).extracting(n -> n.feature().getId()).containsExactly(common.getId());
		assertThat(cell(ov, common.getId(), sw.id()).todoCount()).isEqualTo(1);
		assertThat(cell(ov, common.getId(), hw.id()).totalCount()).isEqualTo(1);
		assertThat(cell(ov, null, general.id()).totalCount()).isEqualTo(1);

		// 팀 리더(dev)는 자기 팀(HW)만 붙이고 뗀다
		TestContexts.login(dev.getEmail());
		assertThatThrownBy(() -> issues.replaceFeatureSpaces(project.getId(), common.getId(), List.of(hw.id())))
			.isInstanceOf(AccessDeniedException.class); // SW 빼기 = 남의 팀
		assertThat(issues.replaceFeatureSpaces(project.getId(), common.getId(), List.of(sw.id()))).containsExactly(sw.id());
	}

	private static OverviewCell cell(ProjectOverview ov, String featureId, String spaceId) {
		return ov.cells().stream()
			.filter(c -> java.util.Objects.equals(c.featureId(), featureId) && spaceId.equals(c.spaceId()))
			.findFirst().orElseThrow();
	}
}
