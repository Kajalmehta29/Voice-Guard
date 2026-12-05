package com.voiceguard.policy.registry;

import com.voiceguard.security.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/policies")
public class PolicyController {

    private final PolicyRegistryService registryService;

    public PolicyController(PolicyRegistryService registryService) {
        this.registryService = registryService;
    }

    @GetMapping
    public List<PolicyRegistryService.PolicyDto> listPolicies(
            @RequestParam(defaultValue = "false") boolean activeOnly
    ) {
        return registryService.listPolicies(activeOnly);
    }

    @PostMapping
    public ResponseEntity<PolicyRegistryService.PolicyDto> createPolicy(
            @Valid @RequestBody PolicyRegistryService.CreatePolicyRequest request,
            @AuthenticationPrincipal AuthenticatedUser actor
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(registryService.createPolicy(request, actor));
    }

    @PutMapping("/{policyId}")
    public PolicyRegistryService.PolicyDto updatePolicy(
            @PathVariable UUID policyId,
            @Valid @RequestBody PolicyRegistryService.UpdatePolicyRequest request,
            @AuthenticationPrincipal AuthenticatedUser actor
    ) {
        return registryService.updatePolicy(policyId, request, actor);
    }

    @PatchMapping("/{policyId}/status")
    public PolicyRegistryService.PolicyDto updateStatus(
            @PathVariable UUID policyId,
            @Valid @RequestBody PolicyStatusRequest request,
            @AuthenticationPrincipal AuthenticatedUser actor
    ) {
        return registryService.updateStatus(policyId, request.active(), actor);
    }

    public record PolicyStatusRequest(@NotNull Boolean active) {
    }
}
