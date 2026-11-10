package io.github.elizabetheldhose.forensic.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Global CORS configuration.
 *
 * <p>Allowed origins come from {@code app.cors.allowed-origins} (comma-separated), which
 * defaults to the local React dev server. Set the {@code APP_CORS_ALLOWED_ORIGINS}
 * environment variable to the deployed UI's HTTPS origin in non-local environments.</p>
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private final String[] allowedOrigins;

    public CorsConfig(
            @Value("${app.cors.allowed-origins:http://localhost:3000}") String[] allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // The guest cart is called from the browser through the Next.js /api rewrite, which
        // forwards the page's Origin header, so the backend sees these calls as cross-origin.
        // The cart needs PATCH and DELETE. This mapping is registered first so it wins for
        // /api/cart/**, and leaves the rule below (investigator and catalog) unchanged.
        registry.addMapping("/api/cart/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET", "POST", "PATCH", "DELETE", "OPTIONS");
        registry.addMapping("/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET", "POST", "PUT", "OPTIONS");
    }
}
