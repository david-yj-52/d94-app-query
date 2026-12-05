package tsh.d94.app.server.apService.cira.dto;

import java.util.List;

/** 작업 공간 요청·응답 (V650) */
public final class SpaceDto {

	private SpaceDto() {
	}

	/** presetTypeId null = 빈 공간(To Do → In Progress → Done + 칸반 1개). adminUserId null = 만든 사람 */
	public record SaveSpace(String name, String key, String description, String presetTypeId, String adminUserId,
		Short sortOrd) {
	}

	/**
	 * presetName = 프리셋 최신 이름(ID 로 조인, 원본 삭제 시 "원본 프리셋 삭제됨", 빈 공간 null).
	 * hasPresetUpdate = 마지막 반영 뒤 프리셋 상태·보드 유형·필드 세트가 바뀌었다 → POST /spaces/{id}/sync-preset (V680)
	 */
	public record Space(String id, String projectId, String name, String key, String description, String presetTypeId,
		String adminUserId, String adminNm, boolean isDefault, short sortOrd, boolean canManage,
		String presetName, Integer presetVersion, Integer appliedPresetVersion, boolean hasPresetUpdate) {
	}

	/** 프리셋 반영 결과: 새로 붙인 상태 이름·필드 수 */
	public record PresetSyncResult(Space space, List<String> addedStatuses, int addedFields) {
	}
}
