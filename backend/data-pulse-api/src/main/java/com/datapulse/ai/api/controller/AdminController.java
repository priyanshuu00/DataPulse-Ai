package com.datapulse.ai.api.controller;

import com.datapulse.ai.api.service.AdminService;
import com.datapulse.ai.shared.dto.AdminDtos.AdminDatasetResponse;
import com.datapulse.ai.shared.dto.AdminDtos.AdminOverviewResponse;
import com.datapulse.ai.shared.dto.AdminDtos.AdminUserResponse;
import com.datapulse.ai.shared.dto.AdminDtos.InviteCodeResponse;
import com.datapulse.ai.shared.dto.AdminDtos.UpdateUserStatusRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Company admin console. Access is restricted to COMPANY_ADMIN by SecurityConfig and AdminService. */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final AdminService adminService;

    public AdminController(AdminService adminService) {
        this.adminService = adminService;
    }

    @GetMapping("/overview")
    public ResponseEntity<AdminOverviewResponse> getOverview() {
        return ResponseEntity.ok(adminService.getOverview());
    }

    @GetMapping("/users")
    public ResponseEntity<List<AdminUserResponse>> getUsers() {
        return ResponseEntity.ok(adminService.getUsers());
    }

    @PatchMapping("/users/{userId}/status")
    public ResponseEntity<AdminUserResponse> updateUserStatus(
            @PathVariable("userId") UUID userId,
            @Valid @RequestBody UpdateUserStatusRequest request) {
        return ResponseEntity.ok(adminService.updateUserStatus(userId, request.status()));
    }

    @PostMapping("/invite-code/regenerate")
    public ResponseEntity<InviteCodeResponse> regenerateInviteCode() {
        return ResponseEntity.ok(adminService.regenerateInviteCode());
    }

    @GetMapping("/datasets")
    public ResponseEntity<List<AdminDatasetResponse>> getDatasets() {
        return ResponseEntity.ok(adminService.getDatasets());
    }
}
