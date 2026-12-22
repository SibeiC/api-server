package com.chencraft.common.security;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Set;

/**
 * The device behind an mTLS request, as established by
 * {@link com.chencraft.common.filter.MtlsVerificationFilter}.
 *
 * @param deviceId machine the certificate was issued to
 * @param scopes   what that machine may do
 */
public record ClientIdentity(String deviceId, Set<Scope> scopes) {
    private static final String ATTRIBUTE = ClientIdentity.class.getName();

    public void attachTo(HttpServletRequest request) {
        request.setAttribute(ATTRIBUTE, this);
    }

    /**
     * @return the verified identity, or null when the request did not pass the mTLS filter
     */
    public static ClientIdentity from(HttpServletRequest request) {
        return (ClientIdentity) request.getAttribute(ATTRIBUTE);
    }
}
