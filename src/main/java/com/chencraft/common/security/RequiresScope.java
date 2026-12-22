package com.chencraft.common.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the scopes (all of them) a client certificate needs to call a {@code /secure} endpoint.
 * An empty value means any verified device may call it. Every {@code /secure} endpoint must carry this
 * annotation: {@link ScopeInterceptor} rejects calls to those that do not.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresScope {
    Scope[] value();
}
