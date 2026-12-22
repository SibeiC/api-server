package com.chencraft.api.secure;

import com.chencraft.api.ApiException;
import com.chencraft.common.component.AuthorizationTokenStorage;
import com.chencraft.common.security.ClientIdentity;
import com.chencraft.common.security.Scope;
import com.chencraft.common.service.cert.CertificateService;
import com.chencraft.common.service.cert.MTlsService;
import com.chencraft.model.CertificateRenewal;
import com.chencraft.model.CertificateRevokeRequest;
import com.chencraft.model.DeviceCertificate;
import com.chencraft.model.DeviceScopesRequest;
import com.chencraft.model.OnboardingToken;
import com.chencraft.utils.CertificateUtils;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.servlet.http.HttpServletRequest;
import lombok.NonNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Secure certificate endpoints protected by mTLS. Issues onboarding tokens and processes renewals.
 * Delegates to CertificateService for PKI operations.
 */
@jakarta.annotation.Generated(value = "io.swagger.codegen.v3.generators.java.SpringCodegen", date = "2025-08-22T12:16:37.352130473Z[Etc/UTC]")
@RestController
@SecurityScheme(type = SecuritySchemeType.MUTUALTLS, name = "mTLS")
public class SecureCertificateApiController implements SecureCertificateApi {

    private final AuthorizationTokenStorage tokenStorage;
    private final CertificateService certificateService;
    private final MTlsService mTlsService;
    private final HttpServletRequest request;


    /**
     * Constructs SecureCertificateApiController.
     *
     * @param tokenStorage       storage for onboarding tokens
     * @param certificateService certificate issuance/renewal service
     */
    @Autowired
    public SecureCertificateApiController(AuthorizationTokenStorage tokenStorage,
                                          CertificateService certificateService,
                                          MTlsService mTlsService,
                                          HttpServletRequest request) {
        this.tokenStorage = tokenStorage;
        this.certificateService = certificateService;
        this.mTlsService = mTlsService;
        this.request = request;
    }

    /**
     * Issues a one-time onboarding token used by devices to authorize certificate issuance.
     *
     * @param scopes scopes the certificate issued with the token will have
     * @return HTTP 200 with a generated token
     */
    @Override
    public ResponseEntity<@NonNull OnboardingToken> authorize(List<String> scopes) {
        Set<Scope> requested;
        try {
            requested = scopes.stream().map(String::trim).map(Scope::fromValue).collect(Collectors.toUnmodifiableSet());
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
        return new ResponseEntity<>(tokenStorage.createToken(requested), HttpStatus.OK);
    }

    @Override
    public Flux<@NonNull DeviceCertificate> listDevices() {
        return mTlsService.findActive().map(DeviceCertificate::of);
    }

    @Override
    public Mono<@NonNull ResponseEntity<@NonNull String>> setScopes(DeviceScopesRequest scopesRequest) {
        return mTlsService.setScopes(scopesRequest.deviceId(), scopesRequest.scopes())
                          .map(count -> count == 0
                                  ? ResponseEntity.status(HttpStatus.NOT_FOUND).body("No active certificate for this device.")
                                  : ResponseEntity.ok(count + " records affected."));
    }

    /**
     * Renews the calling device's certificate. The new certificate's CN is always derived from the
     * verified client cert presented at the nginx mTLS boundary; any deviceId in the request body
     * is ignored. Scopes carry over unchanged. Returns a PEM bundle when requested.
     *
     * @param renewal payload — only {@code pemFormat} is honoured
     * @return reactive ResponseEntity from CertificateService, or 401 if no verifiable client cert was presented
     */
    @Override
    public Mono<@NonNull ResponseEntity<?>> renew(CertificateRenewal renewal) {
        String clientCert = request.getHeader("X-Client-Cert");
        if (clientCert == null || clientCert.isBlank()) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        String verifiedDeviceId;
        try {
            verifiedDeviceId = CertificateUtils.extractCNSubject(clientCert);
        } catch (Exception e) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        return certificateService.issueCertificate(verifiedDeviceId, ClientIdentity.from(request).scopes(), renewal.isPemFormat());
    }

    @Override
    public Mono<@NonNull ResponseEntity<@NonNull String>> revoke(CertificateRevokeRequest revokeRequest) {
        if ((revokeRequest.getMongoId() == null || revokeRequest.getMongoId().isBlank()) &&
                (revokeRequest.getFingerprintSha256() == null || revokeRequest.getFingerprintSha256().isBlank()) &&
                (revokeRequest.getDeviceId() == null || revokeRequest.getDeviceId().isBlank())) {
            // Keep the error format for bad request to help clients debug
            return Mono.just(ResponseEntity.badRequest().body("One of mongoId, deviceId, or fingerprintSha256 is required"));
        }

        String reason = revokeRequest.getRevokeReason();

        if (revokeRequest.getMongoId() != null && !revokeRequest.getMongoId().isBlank()) {
            return mTlsService.revokeById(revokeRequest.getMongoId(), reason)
                              .map(found -> ResponseEntity.ok(found ? "1 record affected. " : "0 records affected."));
        }

        if (revokeRequest.getFingerprintSha256() != null && !revokeRequest.getFingerprintSha256().isBlank()) {
            return mTlsService.revokeByFingerprint(revokeRequest.getFingerprintSha256(), reason)
                              .map(found -> ResponseEntity.ok(found ? "1 record affected. " : "0 records affected."));
        }

        // deviceId path: revoke all active certificates for the device
        return mTlsService.revokeByDeviceId(revokeRequest.getDeviceId(), reason)
                          .map(count -> ResponseEntity.ok(count + " records affected. "));
    }
}
