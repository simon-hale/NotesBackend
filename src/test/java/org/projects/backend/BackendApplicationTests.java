package org.projects.backend;

import org.junit.jupiter.api.Test;
import org.projects.backend.service.STService;
import org.projects.backend.storage.ObjectCleanup;
import org.projects.backend.storage.ObjectsStore;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

// Keep this smoke test independent of the deployment environment and real storage.
@SpringBootTest(properties = {
        "spring.config.location=optional:classpath:/notes-test-only.properties",
        "spring.datasource.url=jdbc:h2:mem:notes_context;MODE=MySQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "app.cors.allowed-origins=https://example.invalid",
        "jwt.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "aliyun.oss.bucket=test-bucket",
        "aliyun.oss.region=oss-cn-shanghai"
})
@MockitoBean(types = {STService.class, ObjectsStore.class, ObjectCleanup.class})
class BackendApplicationTests {
    @Test
    void contextLoads() {
    }
}
