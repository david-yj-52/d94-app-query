package tsh.d94.app.server.interfaces.controller.cira;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import tsh.d94.app.server.apService.cira.CiraDocsService;
import tsh.d94.app.server.apService.cira.IssueService;
import tsh.d94.app.server.apService.cira.dto.ChangeStatusRequest;
import tsh.d94.app.server.apService.cira.dto.CreateIssueRequest;
import tsh.d94.app.server.apService.cira.dto.IssueFilterRequest;
import tsh.d94.app.server.apService.cira.dto.IssueResponse;
import tsh.d94.app.server.apService.cira.dto.IssueTypeResponse;
import tsh.d94.app.server.apService.cira.dto.IssueStatusResponse;
import tsh.d94.app.server.apService.cira.dto.UpdateIssueRequest;
import tsh.d94.lib.core.interfaces.rest.ApiResponse;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class IssueController {

	private final IssueService issueService;
	private final CiraDocsService ciraDocsService;

	@PostMapping("/projects/{projectId}/issues")
	public ApiResponse<IssueResponse> createIssue(
		@PathVariable String projectId,
		@Valid @RequestBody CreateIssueRequest request
	) {
		return ApiResponse.ok(issueService.createIssue(projectId, request));
	}

	@GetMapping("/projects/{projectId}/issues")
	public ApiResponse<Page<IssueResponse>> listIssues(
		@PathVariable String projectId,
		IssueFilterRequest filter,
		Pageable pageable
	) {
		return ApiResponse.ok(issueService.listIssues(projectId, filter, pageable));
	}

	@GetMapping("/issues/{issueId}")
	public ApiResponse<IssueResponse> getIssue(@PathVariable String issueId) {
		// 설명 = Docs 메인 노트 (레거시 CONTENT 는 이때 노트로 이관)
		return ApiResponse.ok(ciraDocsService.attachMain(issueService.getIssue(issueId)));
	}

	@PutMapping("/issues/{issueId}")
	public ApiResponse<IssueResponse> updateIssue(
		@PathVariable String issueId,
		@RequestBody UpdateIssueRequest request
	) {
		return ApiResponse.ok(issueService.updateIssue(issueId, request));
	}

	@DeleteMapping("/issues/{issueId}")
	public ApiResponse<Void> deleteIssue(@PathVariable String issueId) {
		issueService.deleteIssue(issueId);
		return ApiResponse.noContent();
	}

	@PutMapping("/issues/{issueId}/status")
	public ApiResponse<IssueResponse> changeStatus(
		@PathVariable String issueId,
		@Valid @RequestBody ChangeStatusRequest request
	) {
		return ApiResponse.ok(issueService.changeStatus(issueId, request));
	}

	@GetMapping("/issues/{issueId}/available-transitions")
	public ApiResponse<List<IssueStatusResponse>> getAvailableTransitions(@PathVariable String issueId) {
		return ApiResponse.ok(issueService.getAvailableTransitions(issueId));
	}

	/** 2단계 Feature 트리 — COMMON 이 항상 먼저. spaceId 를 주면 UNIT 은 그 공간 것만 */
	@GetMapping("/projects/{projectId}/features")
	public ApiResponse<List<IssueService.FeatureNode>> features(@PathVariable String projectId,
		@RequestParam(required = false) String spaceId) {
		return ApiResponse.ok(issueService.getFeatureTree(projectId, spaceId));
	}

	/** 공통 Feature 에 참여하는 작업 공간(팀) 교체 — 넣고 빼는 공간의 관리자 또는 프로젝트 ADMIN (V680) */
	@PutMapping("/projects/{projectId}/features/{featureId}/spaces")
	public ApiResponse<List<String>> replaceFeatureSpaces(@PathVariable String projectId, @PathVariable String featureId,
		@RequestBody FeatureSpacesRequest req) {
		return ApiResponse.ok(issueService.replaceFeatureSpaces(projectId, featureId, req.spaceIds()));
	}

	public record FeatureSpacesRequest(List<String> spaceIds) {
	}

	/** 이슈 생성 화면의 유형 선택용 (전역 목록) */
	@GetMapping("/issue-types")
	public ApiResponse<List<IssueTypeResponse>> getIssueTypes() {
		return ApiResponse.ok(issueService.getIssueTypes());
	}
}
