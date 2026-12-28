package com.bluephizz.admin.web;

import com.bluephizz.admin.service.AdminService;
import com.bluephizz.admin.service.AdminService.CreatedApiKey;
import com.bluephizz.admin.store.AdminRepository.TenantRecord;
import com.bluephizz.common.Algorithm;
import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.FailureMode;
import com.bluephizz.common.PolicyRule;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/v1")
public class AdminController {

    private final AdminService adminService;

    public AdminController(AdminService adminService) {
        this.adminService = adminService;
    }

    // --- Tenants ---

    @PostMapping("/tenants")
    public ResponseEntity<TenantRecord> createTenant(@Valid @RequestBody TenantRequest req) {
        boolean enabled = req.enabled() == null || req.enabled();
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adminService.upsertTenant(req.id(), req.name(), enabled));
    }

    @PutMapping("/tenants/{id}")
    public TenantRecord updateTenant(@PathVariable String id, @Valid @RequestBody TenantUpdateRequest req) {
        boolean enabled = req.enabled() == null || req.enabled();
        return adminService.upsertTenant(id, req.name(), enabled);
    }

    @GetMapping("/tenants")
    public List<TenantRecord> listTenants() {
        return adminService.listTenants();
    }

    @GetMapping("/tenants/{id}")
    public ResponseEntity<TenantRecord> getTenant(@PathVariable String id) {
        return adminService.getTenant(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/tenants/{id}")
    public ResponseEntity<TenantRecord> deleteTenant(@PathVariable String id) {
        return adminService.disableTenant(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    // --- API Keys ---

    @PostMapping("/api-keys")
    public ResponseEntity<CreatedApiKey> createApiKey(@Valid @RequestBody ApiKeyRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adminService.createApiKey(req.tenantId()));
    }

    @GetMapping("/api-keys")
    public List<ApiKeyEntry> listApiKeys(@RequestParam(required = false) String tenantId) {
        return adminService.listApiKeys(tenantId);
    }

    @GetMapping("/api-keys/{keyHash}")
    public ResponseEntity<ApiKeyEntry> getApiKey(@PathVariable String keyHash) {
        return adminService.getApiKey(keyHash)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/api-keys/{keyHash}")
    public ResponseEntity<ApiKeyEntry> revokeApiKey(@PathVariable String keyHash) {
        return adminService.disableApiKey(keyHash)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    // --- Policies ---

    @PostMapping("/policies")
    public ResponseEntity<PolicyRule> createPolicy(@Valid @RequestBody PolicyRequest req) {
        boolean enabled = req.enabled() == null || req.enabled();
        PolicyRule created = adminService.createPolicy(
                req.tenantId(), req.routeId(), req.algorithm(),
                req.capacity(), req.refillPerSecond(), req.windowMs(), req.limitCount(),
                req.failureMode(), enabled);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/policies/{id}")
    public ResponseEntity<PolicyRule> updatePolicy(@PathVariable UUID id, @Valid @RequestBody PolicyUpdateRequest req) {
        boolean enabled = req.enabled() == null || req.enabled();
        return adminService.updatePolicy(
                        id, req.routeId(), req.algorithm(),
                        req.capacity(), req.refillPerSecond(), req.windowMs(), req.limitCount(),
                        req.failureMode(), enabled)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/policies")
    public List<PolicyRule> listPolicies(@RequestParam(required = false) String tenantId) {
        return adminService.listPolicies(tenantId);
    }

    @GetMapping("/policies/{id}")
    public ResponseEntity<PolicyRule> getPolicy(@PathVariable UUID id) {
        return adminService.getPolicy(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/policies/{id}")
    public ResponseEntity<PolicyRule> deletePolicy(@PathVariable UUID id) {
        return adminService.disablePolicy(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    public record TenantRequest(@NotBlank String id, @NotBlank String name, Boolean enabled) {
    }

    public record TenantUpdateRequest(@NotBlank String name, Boolean enabled) {
    }

    public record ApiKeyRequest(@NotBlank String tenantId) {
    }

    public record PolicyRequest(
            @NotBlank String tenantId,
            String routeId,
            @NotNull Algorithm algorithm,
            Integer capacity,
            BigDecimal refillPerSecond,
            Long windowMs,
            Integer limitCount,
            FailureMode failureMode,
            Boolean enabled
    ) {
    }

    public record PolicyUpdateRequest(
            String routeId,
            @NotNull Algorithm algorithm,
            Integer capacity,
            BigDecimal refillPerSecond,
            Long windowMs,
            Integer limitCount,
            FailureMode failureMode,
            Boolean enabled
    ) {
    }
}
