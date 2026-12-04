package io.github.elizabetheldhose.forensic.auth.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@org.springframework.context.annotation.Profile("!demo")
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfig {
}
