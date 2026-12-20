package com.kakum.lodge.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * {@code docs/openapi.json} is a committed copy of the generated OpenAPI document, so the contract can be read
 * in the repository without running the application. This test fails when the code and the copy drift apart.
 * To refresh the copy after an intended API change, run {@code ./mvnw test -Dopenapi.snapshot.write=true}.
 */
@SpringBootTest
@AutoConfigureMockMvc
class OpenApiSnapshotTest {

    private static final Path SNAPSHOT = Path.of("docs", "openapi.json");
    private static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    @Autowired
    private MockMvc mockMvc;

    @Test
    void theCommittedSpecMatchesTheGeneratedOne() throws Exception {
        String body = mockMvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString();
        JsonNode generated = withoutServers(JSON.readTree(body));

        if (Boolean.getBoolean("openapi.snapshot.write")) {
            Files.writeString(SNAPSHOT, JSON.writeValueAsString(generated) + System.lineSeparator());
        }

        assertThat(Files.exists(SNAPSHOT))
                .as("%s is missing; run ./mvnw test -Dopenapi.snapshot.write=true", SNAPSHOT).isTrue();
        assertThat(JSON.readTree(Files.readString(SNAPSHOT)))
                .as("%s is out of date; run ./mvnw test -Dopenapi.snapshot.write=true and commit it", SNAPSHOT)
                .isEqualTo(generated);
    }

    /** The server URL depends on where the document is fetched from, so it is not part of the contract. */
    private static JsonNode withoutServers(JsonNode spec) {
        ((ObjectNode) spec).remove("servers");
        return spec;
    }
}
