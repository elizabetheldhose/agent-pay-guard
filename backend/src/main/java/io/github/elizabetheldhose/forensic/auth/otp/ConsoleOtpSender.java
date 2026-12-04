package io.github.elizabetheldhose.forensic.auth.otp;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Local development only: prints the code to the console instead of sending an SMS. This is the
 * one place a full phone number and code are logged.
 */
@Slf4j
@Component
@Profile("dev & !demo & !prod")
public class ConsoleOtpSender implements OtpSender {
    @Override
    public void send(String phoneE164, String code) {
        log.warn("[DEV ONLY] Sign-in code for {} is {}", phoneE164, code);
    }
}
