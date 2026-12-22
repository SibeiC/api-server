package com.chencraft.common.service.cert;

import com.chencraft.common.security.Scope;
import lombok.NonNull;
import org.springframework.http.ResponseEntity;
import reactor.core.publisher.Mono;

import java.util.Set;

public interface CertificateService {
    Mono<@NonNull ResponseEntity<?>> issueCertificate(String deviceId, Set<Scope> scopes, boolean pemFormat);
}
