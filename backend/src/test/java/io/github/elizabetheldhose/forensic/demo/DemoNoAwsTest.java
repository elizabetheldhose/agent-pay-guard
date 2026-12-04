package io.github.elizabetheldhose.forensic.demo;

import io.github.elizabetheldhose.forensic.config.AwsConfig;
import io.github.elizabetheldhose.forensic.service.ForensicRagService;
import io.github.elizabetheldhose.forensic.service.ForensicSearchService;
import io.github.elizabetheldhose.forensic.service.S3PresignService;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.sqs.SqsClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The demo never touches AWS: no client is created (this context was started with no AWS setting at all, not even
 * the OpenSearch endpoint), so a small host does not pay for them in memory, and the investigator endpoints that need
 * them do not exist.
 */
class DemoNoAwsTest extends DemoTestSupport {
    @Autowired ApplicationContext context;

    @Test
    void noAwsClientOrServiceIsLoaded() {
        for (Class<?> type : new Class<?>[] {AwsConfig.class, S3Client.class, S3Presigner.class, SqsClient.class,
                OpenSearchClient.class, BedrockRuntimeAsyncClient.class, ForensicRagService.class,
                ForensicSearchService.class, S3PresignService.class}) {
            assertThat(context.getBeanNamesForType(type)).as(type.getSimpleName()).isEmpty();
        }
    }

    @Test
    void theInvestigatorEndpointsDoNotExist() throws Exception {
        for (String path : new String[] {"/api/v1/reports/search", "/api/v1/uploads/presigned-url"}) {
            assertThat(mockMvc.perform(get(path)).andReturn().getResponse().getStatus()).as(path).isEqualTo(404);
        }
    }

    @Test
    void theShopStillWorksWithoutThem() throws Exception {
        assertThat(getJson("/api/categories", null).size()).isPositive();
    }
}
