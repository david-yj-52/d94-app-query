package tsh.d94.app.server.data.orm.cira.ciraFeatureSpace;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

/**
 * 공통 Feature ↔ 작업 공간(팀) 매핑 SN_CIRA_FEATURE_SPACE (V680) 과 프로젝트 종합 뷰 집계.
 * ponytail: 매핑 테이블 하나라 엔티티 없이 JdbcTemplate (CiraFieldAccess 와 같은 방식)
 */
@Service
@RequiredArgsConstructor
public class SnCiraFeatureSpaceAccess {

	/** featureId null = Feature 미지정 Task. UNIT Feature 아래 Task 는 그 상위 COMMON Feature 로 합산 */
	public record Cell(String featureId, String spaceId, String category, long count) {}

	private final JdbcTemplate jdbc;

	/** featureId → 매핑된 spaceId 들 (프로젝트 전체) */
	public Map<String, List<String>> spacesByFeature(String projectId) {
		Map<String, List<String>> out = new HashMap<>();
		jdbc.query("select FEATURE_ID, SPACE_ID from SN_CIRA_FEATURE_SPACE where PROJECT_ID=? order by CREATED_AT",
			r -> {
				out.computeIfAbsent(r.getString(1), k -> new java.util.ArrayList<>()).add(r.getString(2));
			}, projectId);
		return out;
	}

	public List<String> spaceIds(String featureId) {
		return jdbc.queryForList("select SPACE_ID from SN_CIRA_FEATURE_SPACE where FEATURE_ID=? order by CREATED_AT",
			String.class, featureId);
	}

	public void ensure(String projectId, String featureId, String spaceId, String userId) {
		jdbc.update("""
			insert into SN_CIRA_FEATURE_SPACE(PROJECT_ID, FEATURE_ID, SPACE_ID, CREATED_BY) values(?,?,?,?)
			on conflict (FEATURE_ID, SPACE_ID) do nothing""", projectId, featureId, spaceId, userId);
	}

	public void remove(String featureId, Collection<String> spaceIds) {
		spaceIds.forEach(sid -> jdbc.update("delete from SN_CIRA_FEATURE_SPACE where FEATURE_ID=? and SPACE_ID=?", featureId, sid));
	}

	public void deleteBySpace(String spaceId) {
		jdbc.update("delete from SN_CIRA_FEATURE_SPACE where SPACE_ID=?", spaceId);
	}

	/** Feature 가 아닌 살아 있는 이슈를 (행 Feature, 공간, 상태 분류) 로 센다 */
	public List<Cell> overviewCells(String projectId) {
		return jdbc.query("""
			select case when f.FEATURE_SCOPE = 'UNIT' and f.FEATURE_ID is not null then f.FEATURE_ID else i.FEATURE_ID end,
			       i.SPACE_ID, st.CATEGORY, count(*)
			from SN_CIRA_ISSUE i
			         left join SN_CIRA_ISSUE f on f.OBJ_ID = i.FEATURE_ID
			         join SN_CIRA_ISSUE_STATUS st on st.OBJ_ID = i.STATUS_ID
			where i.PROJECT_ID = ? and i.FEATURE_SCOPE is null and i.DELETED_AT is null
			group by 1, 2, 3""",
			(r, n) -> new Cell(r.getString(1), r.getString(2), r.getString(3), r.getLong(4)), projectId);
	}
}
