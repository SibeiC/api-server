package com.chencraft.common.security;

import com.chencraft.common.component.AlertMessenger;
import com.chencraft.common.config.SecurePathConfig;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.Nonnull;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Authorizes {@code /secure} endpoints: the mTLS filter says who is calling, this decides whether that
 * device may. Denies by default, both when an endpoint has no {@link RequiresScope} and when the request
 * carries no verified identity.
 */
@Slf4j
@Component
public class ScopeInterceptor implements HandlerInterceptor {
    private final AlertMessenger alertMessenger;
    /** Device + scopes already alerted on, so a denied cron job sends one email a day rather than one a run. */
    private final Cache<String, Boolean> alerted = Caffeine.newBuilder()
                                                           .maximumSize(1_000)
                                                           .expireAfterWrite(Duration.ofDays(1))
                                                           .build();

    public ScopeInterceptor(AlertMessenger alertMessenger) {
        this.alertMessenger = alertMessenger;
    }

    @Override
    public boolean preHandle(@Nonnull HttpServletRequest request,
                             @Nonnull HttpServletResponse response,
                             @Nonnull Object handler) throws IOException {
        if (!(handler instanceof HandlerMethod method) || !SecurePathConfig.isSecureController(method.getBeanType())) {
            return true;
        }

        ClientIdentity identity = ClientIdentity.from(request);
        if (identity == null) {
            log.warn("Rejecting {} {}: no verified client identity", request.getMethod(), request.getRequestURI());
            return deny(response, HttpServletResponse.SC_UNAUTHORIZED, "mTLS required");
        }

        RequiresScope required = method.getMethodAnnotation(RequiresScope.class);
        if (required == null) {
            log.error("{} has no @RequiresScope, rejecting", method);
            return deny(response, HttpServletResponse.SC_FORBIDDEN, "Endpoint declares no scope");
        }

        String missing = Arrays.stream(required.value())
                               .filter(scope -> !identity.scopes().contains(scope))
                               .map(Scope::getValue)
                               .collect(Collectors.joining(", "));
        if (missing.isEmpty()) {
            return true;
        }

        log.warn("Rejecting {} {} from {}: missing scope {}",
                 request.getMethod(), request.getRequestURI(), identity.deviceId(), missing);
        if (alerted.asMap().putIfAbsent(identity.deviceId() + '|' + missing, true) == null) {
            alertMessenger.alertScopeDenied(identity.deviceId(), request.getMethod() + " " + request.getRequestURI(), missing);
        }
        return deny(response, HttpServletResponse.SC_FORBIDDEN, "Missing scope: " + missing);
    }

    /** {@code message} must be JSON-safe; callers only pass constants and scope names. */
    private static boolean deny(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"status\":" + status + ",\"message\":\"" + message + "\"}");
        return false;
    }
}
