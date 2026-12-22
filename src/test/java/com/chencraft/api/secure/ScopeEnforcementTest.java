package com.chencraft.api.secure;

import com.chencraft.common.config.MongoConfig;
import com.chencraft.common.config.SecurePathConfig;
import com.chencraft.common.mongo.CertificateRepository;
import com.chencraft.common.security.RequiresScope;
import com.chencraft.common.security.Scope;
import com.chencraft.common.service.cert.CertificateService;
import com.chencraft.common.service.mail.MailFlag;
import com.chencraft.common.service.mail.MailService;
import com.chencraft.model.OnboardingToken;
import com.chencraft.model.mongo.CertificateRecord;
import com.chencraft.utils.CertificateUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Import(MongoConfig.class)
public class ScopeEnforcementTest {
    private static final String DEVICE = "test-device";
    private static final String NOTIFICATION = "{\"subject\":\"hi\",\"body\":\"there\"}";
    private static String clientCert;

    @Autowired
    private WebTestClient webTestClient;
    @Autowired
    private CertificateRepository certificateRepository;
    @Autowired
    private CacheManager cacheManager;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;
    @MockitoSpyBean
    private CertificateService certificateService;
    @MockitoBean
    private MailService mailService;

    @BeforeAll
    static void loadClientCert() throws Exception {
        try (InputStream in = ScopeEnforcementTest.class.getResourceAsStream("/certs/test-client.crt.pem")) {
            clientCert = new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8)
                    .replace("\r", "").replace("\n", " ").trim();
        }
    }

    @BeforeEach
    void setUp() {
        certificateRepository.deleteAll().block();
        Objects.requireNonNull(cacheManager.getCache("certificatesByFingerprint")).clear();
    }

    private void register(Set<Scope> scopes) {
        register(DEVICE, scopes);
    }

    private void register(String device, Set<Scope> scopes) {
        CertificateRecord record = new CertificateRecord();
        record.setMachineId(device);
        record.setFingerprintSha256(CertificateUtils.computeSha256Fingerprint(clientCert));
        record.setIssuedAt(Instant.now().minusSeconds(60));
        record.setExpiresAt(Instant.now().plusSeconds(3600));
        record.setScopes(scopes);
        certificateRepository.save(record).block();
    }

    private WebTestClient.ResponseSpec call(HttpMethod method, String uri, String json) {
        WebTestClient.RequestBodySpec spec = webTestClient.method(method).uri(uri)
                                                          .header("X-Client-Verify", "SUCCESS")
                                                          .header("X-Client-Cert", clientCert);
        return json == null ? spec.exchange() : spec.contentType(MediaType.APPLICATION_JSON).bodyValue(json).exchange();
    }

    @Test
    void everySecureEndpointDeclaresItsScope() {
        List<String> undeclared = handlerMapping.getHandlerMethods().values().stream()
                                                .filter(m -> SecurePathConfig.isSecureController(m.getBeanType()))
                                                .filter(m -> m.getMethodAnnotation(RequiresScope.class) == null)
                                                .map(Object::toString).toList();
        assertEquals(List.of(), undeclared);
    }

    @Test
    void deviceWithoutScopesCanOnlyPingAndRenew() {
        register(null);

        call(HttpMethod.GET, "/secure/ping", null).expectStatus().isOk();
        call(HttpMethod.POST, "/secure/certificate/renew", "{}").expectStatus().isOk();
        register(null);

        call(HttpMethod.GET, "/secure/file/gpg.sec", null).expectStatus().isForbidden();
        call(HttpMethod.DELETE, "/secure/file/x?namespace=PRIVATE", null).expectStatus().isForbidden();
        call(HttpMethod.GET, "/secure/github/file?repo=a&path=b", null).expectStatus().isForbidden();
        call(HttpMethod.PUT, "/secure/cloudflare/ddns", "{}").expectStatus().isForbidden();
        call(HttpMethod.GET, "/secure/healthcheck/targets", null).expectStatus().isForbidden();
        call(HttpMethod.POST, "/secure/healthcheck/targets", "{}").expectStatus().isForbidden();
        call(HttpMethod.DELETE, "/secure/healthcheck/targets/x", null).expectStatus().isForbidden();
        call(HttpMethod.POST, "/secure/notify", NOTIFICATION).expectStatus().isForbidden();
        call(HttpMethod.GET, "/secure/authorize", null).expectStatus().isForbidden();
        call(HttpMethod.GET, "/secure/certificate/devices", null).expectStatus().isForbidden();
        call(HttpMethod.PUT, "/secure/certificate/scopes", "{}").expectStatus().isForbidden();
        call(HttpMethod.POST, "/secure/certificate/revoke", "{}").expectStatus().isForbidden();
    }

    @Test
    void grantedScopeOpensOnlyItsEndpoint_andDenialIsAlertedOnce() {
        // Own device name: alerts are deduplicated per device for the lifetime of the app
        register("alert-test-device", Set.of(Scope.NOTIFY_SEND));

        call(HttpMethod.POST, "/secure/notify", NOTIFICATION).expectStatus().isAccepted();
        for (int i = 0; i < 2; i++) {
            call(HttpMethod.GET, "/secure/file/gpg.sec", null)
                    .expectStatus().isForbidden()
                    .expectBody().jsonPath("$.message").isEqualTo("Missing scope: file:read");
        }
        verify(mailService, timeout(2000).times(1))
                .sendMail(anyString(), eq(MailFlag.WARNING), contains("alert-test-device denied: missing scope file:read"), anyString());
    }

    @Test
    void renewalKeepsScopes() {
        register(Set.of(Scope.DNS_WRITE));
        call(HttpMethod.POST, "/secure/certificate/renew", "{}").expectStatus().isOk();
        verify(certificateService).issueCertificate(DEVICE, Set.of(Scope.DNS_WRITE), false);
    }

    @Test
    void onboardingTokenDecidesTheScopesOfTheNewDevice() {
        register(Set.of(Scope.CERT_ADMIN));
        OnboardingToken token = call(HttpMethod.GET, "/secure/authorize?scopes=file:read,dns:write", null)
                .expectStatus().isOk().expectBody(OnboardingToken.class).returnResult().getResponseBody();
        assertNotNull(token);
        assertEquals(Set.of(Scope.FILE_READ, Scope.DNS_WRITE), token.getScopes());

        String issue = "/certificate/issue?deviceId=new-box&token=" + token.getKey();
        webTestClient.get().uri(issue).exchange().expectStatus().isOk();
        verify(certificateService).issueCertificate("new-box", Set.of(Scope.FILE_READ, Scope.DNS_WRITE), false);
        webTestClient.get().uri(issue).exchange().expectStatus().isUnauthorized();
    }

    @Test
    void unknownScopeIsRejected() {
        register(Set.of(Scope.CERT_ADMIN));
        call(HttpMethod.GET, "/secure/authorize?scopes=file:reed", null).expectStatus().isBadRequest();
        call(HttpMethod.PUT, "/secure/certificate/scopes", "{\"deviceId\":\"test-device\",\"scopes\":[\"root\"]}")
                .expectStatus().isBadRequest();
    }

    @Test
    void changedScopesApplyToTheNextRequest() {
        register(Set.of(Scope.CERT_ADMIN));
        call(HttpMethod.POST, "/secure/notify", NOTIFICATION).expectStatus().isForbidden();

        call(HttpMethod.PUT, "/secure/certificate/scopes",
             "{\"deviceId\":\"test-device\",\"scopes\":[\"cert:admin\",\"notify:send\"]}").expectStatus().isOk();

        call(HttpMethod.POST, "/secure/notify", NOTIFICATION).expectStatus().isAccepted();
        call(HttpMethod.GET, "/secure/certificate/devices", null)
                .expectStatus().isOk()
                .expectBody().jsonPath("$[0].deviceId").isEqualTo(DEVICE).jsonPath("$[0].scopes.length()").isEqualTo(2);
        call(HttpMethod.PUT, "/secure/certificate/scopes", "{\"deviceId\":\"nobody\",\"scopes\":[]}")
                .expectStatus().isNotFound();
    }

    @Test
    void encodedPathDoesNotBypassMtls() {
        webTestClient.get().uri(uriBuilder -> URI.create(uriBuilder.build() + "/%73ecure/ping"))
                     .exchange().expectStatus().isUnauthorized();
    }

    @Test
    void openApiDocumentsScopes() {
        String spec = webTestClient.mutate().codecs(c -> c.defaultCodecs().maxInMemorySize(4 << 20)).build()
                                   .get().uri("/v3/api-docs").exchange().expectStatus().isOk()
                                   .expectBody(String.class).returnResult().getResponseBody();
        assertTrue(Objects.requireNonNull(spec).contains("Required scope: `dns:write`"));
    }
}
