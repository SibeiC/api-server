package com.chencraft.model;

import com.chencraft.common.security.Scope;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.Set;

public record DeviceScopesRequest(
        @Schema(description = "Device whose active certificates are updated", example = "router-home")
        @NotBlank String deviceId,
        @Schema(description = "Complete new set of scopes; an empty list leaves only ping and renew", example = "[\"notify:send\"]")
        @NotNull Set<@NotNull Scope> scopes) {
}
