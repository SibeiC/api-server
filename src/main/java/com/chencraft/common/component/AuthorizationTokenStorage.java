package com.chencraft.common.component;

import com.chencraft.common.security.Scope;
import com.chencraft.model.OnboardingToken;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class AuthorizationTokenStorage implements Cleanable {
    private static final int TOKEN_EXPIRATION_TIME_IN_MINUTES = 5;

    private final Map<String, OnboardingToken> tokens;
    private final Clock clock;
    private final SecureRandom random;

    @Autowired
    public AuthorizationTokenStorage(Clock clock) {
        this.tokens = new ConcurrentHashMap<>();
        this.clock = clock;
        random = new SecureRandom();
    }

    public OnboardingToken createToken(Set<Scope> scopes) {
        Instant validUntil = clock.instant()
                                  .plusSeconds(TOKEN_EXPIRATION_TIME_IN_MINUTES * 60);
        OnboardingToken token = new OnboardingToken(getKey(), validUntil, scopes);
        tokens.put(token.getKey(), token);
        return token;
    }

    /**
     * Consumes a token: each one works once.
     *
     * @return the token, or empty when it is unknown, already used or expired
     */
    public Optional<OnboardingToken> redeemToken(String key) {
        return Optional.ofNullable(tokens.remove(key))
                       .filter(token -> token.getValidUntil().isAfter(clock.instant()));
    }

    private synchronized String getKey() {
        byte[] bytes = new byte[32]; // 256-bit token
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Override
    public void cleanUp() {
        // Remove expired tokens
        tokens.entrySet().removeIf(entry -> entry.getValue().getValidUntil().isBefore(clock.instant()));
    }
}
