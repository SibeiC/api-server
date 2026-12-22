package com.chencraft.common.component;

import com.chencraft.common.service.executor.TaskExecutor;
import com.chencraft.common.service.mail.MailFlag;
import com.chencraft.common.service.mail.MailService;
import com.chencraft.model.mongo.CertificateRecord;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Sends operational alert emails for notable events in the system (e.g., certificate lifecycle, security signals).
 * <p>
 * Responsibilities
 * - Provides small, purpose-specific helper methods that format and dispatch email notifications via MailService.
 * - Executes email sending on the TaskExecutor to avoid blocking caller threads.
 * <p>
 * Thread-safety
 * - Stateless Spring singleton; delegates side effects to MailService.
 * <p>
 * External I/O
 * - Sends emails using the configured MailService implementation.
 * <p>
 * Configuration
 * - Uses app.alert.recipient as the default recipient for all alerts.
 */
@Slf4j
@Component
public class AlertMessenger {
    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z");

    private final TaskExecutor taskExecutor;
    private final MailService mailService;
    private DateTimeFormatter timestampFormatter;

    @Value("${app.alert.recipient}")
    private String defaultRecipient;

    @Value("${app.alert.timezone:Asia/Shanghai}")
    private String alertTimezone;

    @Autowired
    public AlertMessenger(TaskExecutor taskExecutor, MailService mailService) {
        this.taskExecutor = taskExecutor;
        this.mailService = mailService;
    }

    @PostConstruct
    void initTimestampFormatter() {
        this.timestampFormatter = TIMESTAMP_FORMAT.withZone(ZoneId.of(alertTimezone));
    }

    private String formatTimestamp(Instant ts) {
        return ts == null ? null : timestampFormatter.format(ts);
    }

    /**
     * Sends an alert email that the certificate for the given host is expiring or has expired.
     *
     * @param hostname                  identifier of the machine or host the certificate was issued to; not null
     * @param validUntil                certificate validity end date (LocalDate in system/default zone); not null
     * @param isExpired                 true if the certificate has already expired, false if it is just expiring soon
     * @param includeInstallSuggestions whether to append issuance/installation guidance links to the message
     */
    public void alertCertificateExpiry(String hostname, LocalDate validUntil, boolean isExpired, boolean includeInstallSuggestions) {
        log.info("Sending alert for certificate {} {}: {}", isExpired ? "expired" : "expiring soon", hostname, validUntil);

        String statusSubject = isExpired ? "has expired" : "is expiring soon";
        String statusBody = isExpired ? "expired on " : "will expire on ";
        MailFlag flag = isExpired ? MailFlag.ERROR : MailFlag.WARNING;

        String subject = "Certificate for " + hostname + " " + statusSubject;
        String body = "Certificate for " + hostname + " " + statusBody + validUntil + ".";

        if (includeInstallSuggestions) {
            body += """
                    
                    
                    Certificate issuance script is available at https://github.com/SibeiC/ToyUtils/blob/master/mTLS/intermediate.sh
                    
                    Installation script is available at https://github.com/SibeiC/ToyUtils/blob/master/mTLS/install_intermediate.sh""";
        }

        String finalBody = body;
        taskExecutor.execute(() -> mailService.sendMail(defaultRecipient, flag, subject, finalBody));
    }

    public void alertUnauthorizedGitHubToken(String repoName) {
        log.info("Sending alert for unauthorized GitHub token: {}", repoName);

        String subject = "Unauthorized GitHub token detected";
        String body = "Unauthorized GitHub token detected for repository " + repoName + ".\n\n"
                + "Please check your GitHub token and/or retrigger the endpoint.";
        taskExecutor.execute(() -> mailService.sendMail(defaultRecipient, MailFlag.ERROR, subject, body));
    }

    public void alertRevokedCertificateAccess(CertificateRecord certRecord, String endpoint) {
        log.info("Sending alert for revoked certificate access: {}", certRecord.getFingerprintSha256());

        String subject = "Revoked certificate detected";
        String body = "Someone attempted to access endpoint " + endpoint + " with a revoked certificate issued for " + certRecord.getMachineId() + ".\n\n"
                + "Certificate fingerprint: " + certRecord.getFingerprintSha256();
        taskExecutor.execute(() -> mailService.sendMail(defaultRecipient, MailFlag.ERROR, subject, body));
    }

    /**
     * Sends an alert email that a device was refused an endpoint its certificate has no scope for.
     */
    public void alertScopeDenied(String deviceId, String endpoint, String missingScopes) {
        log.info("Sending alert for scope denial: {} {}", deviceId, endpoint);

        String subject = "Device " + deviceId + " denied: missing scope " + missingScopes;
        String body = deviceId + " called " + endpoint + " but its certificate lacks scope " + missingScopes + ".\n\n"
                + "If this is expected, grant it with PUT /secure/certificate/scopes. If not, the device may be compromised.\n"
                + "Repeats are not emailed for 24 hours.";
        taskExecutor.execute(() -> mailService.sendMail(defaultRecipient, MailFlag.WARNING, subject, body));
    }

    /**
     * Sends an alert email that a file has been uploaded for one-time sharing.
     *
     * @param filename  name of the uploaded file
     * @param accessUrl URL to access the shared file
     */
    public void alertFileShare(String filename, String accessUrl) {
        log.info("Sending alert for file share: {}", filename);

        String subject = "File shared for one-time access";
        String body = "File " + filename + " has been uploaded for one-time sharing.\n\n"
                + "Access URL: " + accessUrl;
        taskExecutor.execute(() -> mailService.sendMail(defaultRecipient, MailFlag.INFO, subject, body));
    }

    /**
     * Sends an alert email that a monitored health-check endpoint has been unresponsive past its threshold.
     *
     * @param name          display name of the target
     * @param url           URL that was being probed
     * @param lastSuccessAt most recent successful probe timestamp; may be null when the target has never succeeded
     * @param lastError     brief description of the latest failure (HTTP status or exception message)
     */
    public void alertHealthCheckDown(String name, String url, Instant lastSuccessAt, String lastError) {
        log.info("Sending alert for unresponsive health-check target: {} ({})", name, url);

        String subject = "Health check failing: " + name;
        String body = "Health-check target '" + name + "' (" + url + ") has been unresponsive.\n\n"
                + "Last successful probe: " + (lastSuccessAt == null ? "never" : formatTimestamp(lastSuccessAt)) + "\n"
                + "Latest failure: " + (lastError == null ? "(no detail)" : lastError);
        taskExecutor.execute(() -> mailService.sendMail(defaultRecipient, MailFlag.ERROR, subject, body));
    }

    /**
     * Sends a recovery email after a health-check target that previously triggered a down alert
     * is responding again. Only intended to be called when an outage alert was actually dispatched —
     * pairs with {@link #alertHealthCheckDown}.
     *
     * @param name          display name of the target
     * @param url           URL that was being probed
     * @param downAlertedAt timestamp when the matching down alert was sent
     * @param recoveredAt   timestamp of the successful probe that ended the outage
     */
    public void alertHealthCheckRecovered(String name, String url, Instant downAlertedAt, Instant recoveredAt) {
        log.info("Sending recovery alert for health-check target: {} ({})", name, url);

        String subject = "Health check recovered: " + name;
        String body = "Health-check target '" + name + "' (" + url + ") is responding again.\n\n"
                + "Down alert sent at: " + formatTimestamp(downAlertedAt) + "\n"
                + "Recovered at: " + formatTimestamp(recoveredAt);
        taskExecutor.execute(() -> mailService.sendMail(defaultRecipient, MailFlag.INFO, subject, body));
    }

    /**
     * Relays a notification submitted by an mTLS-authenticated service to the default alert recipient.
     * The sender device is stamped into both subject and body so the origin is always visible.
     *
     * @param senderDevice CN of the verified client certificate (or a placeholder when unavailable)
     * @param flag         severity flag
     * @param subject      caller-provided subject; CR/LF are collapsed to spaces
     * @param body         caller-provided plain-text body
     */
    public void relayNotification(String senderDevice, MailFlag flag, String subject, String body) {
        String safeSubject = subject.replaceAll("[\\r\\n]+", " ").trim();
        log.info("Relaying notification from {} [{}]: {}", senderDevice, flag, safeSubject);

        String finalSubject = "[" + senderDevice + "] " + safeSubject;
        String finalBody = body + "\n\nSent by device: " + senderDevice;
        taskExecutor.execute(() -> mailService.sendMail(defaultRecipient, flag, finalSubject, finalBody));
    }

    public void testAlert() {
        log.info("Sending test alert");

        String subject = "Test alert";
        String body = "This is a test alert.";
        taskExecutor.execute(() -> mailService.sendMail(defaultRecipient, MailFlag.INFO, subject, body));
    }
}
