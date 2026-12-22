package com.chencraft.common.config;

import com.chencraft.common.security.ScopeInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class SecurePathConfig implements WebMvcConfigurer {
    private final ScopeInterceptor scopeInterceptor;

    public SecurePathConfig(ScopeInterceptor scopeInterceptor) {
        this.scopeInterceptor = scopeInterceptor;
    }

    /**
     * Controllers in this package are served under /secure and subject to scope checks.
     */
    public static boolean isSecureController(Class<?> controller) {
        return controller.getPackageName().startsWith("com.chencraft.api.secure");
    }

    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        // Add prefix /secure to eligible controllers
        configurer.addPathPrefix("secure", SecurePathConfig::isSecureController);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(scopeInterceptor);
    }
}
