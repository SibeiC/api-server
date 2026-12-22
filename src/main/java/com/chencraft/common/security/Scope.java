package com.chencraft.common.security;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * What a client certificate is allowed to do. Scopes live on the server-side
 * {@link com.chencraft.model.mongo.CertificateRecord}, not in the certificate, so they can be changed
 * without reissuing. MongoDB stores the constant name; the API speaks {@link #getValue()}.
 */
public enum Scope {
    FILE_READ("file:read"),
    FILE_WRITE("file:write"),
    GITHUB_READ("github:read"),
    DNS_WRITE("dns:write"),
    HEALTHCHECK_READ("healthcheck:read"),
    HEALTHCHECK_WRITE("healthcheck:write"),
    NOTIFY_SEND("notify:send"),
    /**
     * Onboard devices, revoke certificates and assign scopes. The holder can grant itself or anyone else
     * every other scope, so treat it as full admin.
     */
    CERT_ADMIN("cert:admin");

    private final String value;

    Scope(String value) {
        this.value = value;
    }

    @JsonValue
    public String getValue() {
        return value;
    }

    @JsonCreator
    public static Scope fromValue(String value) {
        return Arrays.stream(values())
                     .filter(scope -> scope.value.equals(value))
                     .findFirst()
                     .orElseThrow(() -> new IllegalArgumentException(
                             "Unknown scope '" + value + "', expected one of: "
                                     + Arrays.stream(values()).map(Scope::getValue).collect(Collectors.joining(", "))));
    }
}
