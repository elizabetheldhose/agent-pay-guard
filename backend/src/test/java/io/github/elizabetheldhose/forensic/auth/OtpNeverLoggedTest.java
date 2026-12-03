package io.github.elizabetheldhose.forensic.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Outside the dev profile a sign-in code appears in no log line: not when it is requested, not when it is checked,
 * and not when it is wrong. (Only the dev-only console sender prints it, and it does not exist here.)
 */
class OtpNeverLoggedTest extends IntegrationTestSupport {
    private static final String PHONE = "+919845122107";

    @Test
    void noLogLineHoldsTheCodeOrTheFullPhoneNumber() throws Exception {
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        root.addAppender(captured);
        try {
            assertThat(requestOtp(PHONE).getResponse().getStatus()).isEqualTo(202);
            String code = otpSender.lastCode(PHONE).orElseThrow();
            // A wrong code first, then the right one.
            String wrong = code.equals("000000") ? "111111" : "000000";
            assertThat(verifyOtp(PHONE, wrong, null).getResponse().getStatus()).isEqualTo(400);
            assertThat(verifyOtp(PHONE, code, null).getResponse().getStatus()).isEqualTo(200);

            assertThat(captured.list).as("the OTP service logs something, so this test can fail").isNotEmpty();
            for (ILoggingEvent event : captured.list) {
                String line = event.getFormattedMessage()
                        + (event.getThrowableProxy() == null ? "" : ThrowableProxyUtil.asString(event.getThrowableProxy()));
                assertThat(line).doesNotContain(code).doesNotContain(wrong).doesNotContain(PHONE)
                        .doesNotContain("9845122107");
            }
        } finally {
            root.detachAppender(captured);
        }
    }
}
