package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.FraudForensicApplication;
import io.github.elizabetheldhose.forensic.support.TestAuthConfig;
import io.github.elizabetheldhose.forensic.support.TestContainers;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.context.ConfigurableApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Payments fail closed: the processor URL has no default and startup fails without it, in every
 * profile; and outside the dev and test profiles the FAKE processor does not exist at all (no beans,
 * no endpoints), so a production deployment can never pay through it.
 */
class PaymentFailClosedTest {

    @Test
    void refusesToStartWithoutAProcessorBaseUrlWhateverTheProfile() {
        for (String profile : new String[] {"", "test"}) {
            assertThatThrownBy(() -> start(profile, null).close())
                    .as("profile '%s'", profile)
                    .satisfies(failure -> {
                        BindValidationException invalid = find(failure, BindValidationException.class);
                        assertThat(invalid).as("root cause of " + failure).isNotNull();
                        assertThat(invalid.getMessage()).contains("base-url");
                    });
        }
    }

    @Test
    void refusesToStartWithABlankProcessorBaseUrl() {
        assertThatThrownBy(() -> start("", "").close())
                .satisfies(failure -> assertThat(find(failure, BindValidationException.class)).isNotNull());
    }

    @Test
    void outsideDevAndTestThereIsNoFakeProcessorAtAll() throws Exception {
        try (ConfigurableApplicationContext context = start("", "https://processor.invalid/v1")) {
            assertThat(Arrays.stream(context.getBeanDefinitionNames()).filter(n -> n.toLowerCase().contains("fakeprocessor")))
                    .as("no fake processor bean").isEmpty();
            assertThat(context.getBeanNamesForType(ProcessorClient.class)).hasSize(1);

            // No controller maps anything under /fake-processor...
            var mappings = context.getBean("requestMappingHandlerMapping", org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class)
                    .getHandlerMethods().keySet();
            assertThat(mappings.stream().flatMap(m -> m.getPathPatternsCondition().getPatterns().stream())
                    .map(Object::toString)).noneMatch(p -> p.startsWith("/fake-processor"));
            assertThat(mappings).as("the real executor's endpoints are there").isNotEmpty();

            // ...so nothing is served there (this application answers any unmapped path with an error).
            String port = context.getEnvironment().getProperty("local.server.port");
            HttpClient http = HttpClient.newHttpClient();
            for (String path : new String[] {"/fake-processor/charges", "/fake-processor/faults"}) {
                HttpResponse<String> response = http.send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).as("GET %s", path).isGreaterThanOrEqualTo(400);
                assertThat(response.body()).doesNotContain("SUCCEEDED", "DECLINED", "NONE");
            }
            HttpResponse<String> post = http.send(HttpRequest.newBuilder(
                            URI.create("http://localhost:" + port + "/fake-processor/faults"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"DECLINE\",\"sticky\":true}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(post.statusCode()).as("the endpoints do not exist").isGreaterThanOrEqualTo(400);
        }
    }

    @Test
    void underTheTestProfileTheFakeProcessorExistsOnceAUrlIsGiven() {
        try (ConfigurableApplicationContext context = start("test", "http://localhost:9/fake-processor")) {
            assertThat(Arrays.stream(context.getBeanDefinitionNames()).filter(n -> n.toLowerCase().contains("fakeprocessor")))
                    .isNotEmpty();
        }
    }

    private static ConfigurableApplicationContext start(String profile, String baseUrl) {
        List<String> args = new ArrayList<>(List.of(TestContainers.connectionArgs()));
        args.addAll(List.of(
                "--server.port=0",
                "--spring.profiles.active=" + profile,
                "--aws.opensearch.endpoint=https://localhost",
                "--aws.s3.bucket-name=test-bucket",
                "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.main.banner-mode=off",
                "--limely.auth.otp-secret=" + TestAuthConfig.OTP_SECRET,
                "--limely.payments.executor.enabled=false",
                "--limely.trust.housekeeping.enabled=false"));
        if (baseUrl != null) {
            args.add("--limely.payments.processor.base-url=" + baseUrl);
        }
        return new SpringApplicationBuilder(FraudForensicApplication.class, TestAuthConfig.class)
                .run(args.toArray(String[]::new));
    }

    private static <T extends Throwable> T find(Throwable failure, Class<T> type) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return type.cast(cause);
            }
        }
        return null;
    }
}
