package com.dndprep;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

class OpenApiContractExportTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void openApiContractIsServedAndExportedWhenRequested() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/openapi.json"))
            .andExpect(status().isOk())
            .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).contains("\"openapi\"");
        assertThat(body).contains("/api/v1/auth/providers");

        boolean exportEnabled = Boolean.parseBoolean(System.getProperty("openapi.export.enabled", "false"));
        if (exportEnabled) {
            Path target = Path.of(System.getProperty("openapi.export.path", "build/openapi.json"));
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.writeString(target, body, StandardCharsets.UTF_8);
        }
    }
}
