package com.chencraft.model;

import com.chencraft.common.security.Scope;
import com.chencraft.model.mongo.CertificateRecord;

import java.time.Instant;
import java.util.Set;

/**
 * An active client certificate and what it may do.
 */
public record DeviceCertificate(String deviceId, String fingerprintSha256, Set<Scope> scopes,
                                Instant issuedAt, Instant expiresAt) {
    public static DeviceCertificate of(CertificateRecord record) {
        return new DeviceCertificate(record.getMachineId(), record.getFingerprintSha256(), record.getScopes(),
                                     record.getIssuedAt(), record.getExpiresAt());
    }
}
