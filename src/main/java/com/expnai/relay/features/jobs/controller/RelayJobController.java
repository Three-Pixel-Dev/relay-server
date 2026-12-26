package com.expnai.relay.features.jobs.controller;

import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.expnai.relay.common.web.ApiResponse;
import com.expnai.relay.features.jobs.JobSchedulerService;
import com.expnai.relay.features.jobs.dto.JobResponse;
import com.expnai.relay.features.jobs.dto.JobRunResponse;
import com.expnai.relay.features.jobs.dto.JobUpdateRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/admin/jobs")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
@Tag(name = "Admin jobs")
public class RelayJobController {

	private final JobSchedulerService jobs;

	@GetMapping
	@Operation(summary = "Background jobs with their time, next run and last result")
	public ApiResponse<List<JobResponse>> list() {
		return ApiResponse.ok("Jobs", jobs.list());
	}

	@GetMapping("/{name}/runs")
	@Operation(summary = "The last 100 runs of a job")
	public ApiResponse<List<JobRunResponse>> runs(@PathVariable String name) {
		return ApiResponse.ok("Job runs", jobs.history(name));
	}

	@PostMapping("/{name}/run")
	@Operation(summary = "Run a job now")
	public ApiResponse<Void> run(@PathVariable String name) {
		jobs.runNow(name);
		return ApiResponse.ok("Job started", null);
	}

	@PutMapping("/{name}")
	@Operation(summary = "Change a job's cron expression (jobs timezone) or switch it on or off")
	public ApiResponse<JobResponse> update(@PathVariable String name, @RequestBody JobUpdateRequest request) {
		return ApiResponse.ok("Job saved", jobs.update(name, request));
	}
}
