package io.pulseops.monitor;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfEnvironmentVariable(named = "DATABASE_TEST_URL", matches = ".+")
@SpringBootTest(properties = {
    "spring.datasource.url=${DATABASE_TEST_URL}",
    "spring.datasource.username=${DATABASE_TEST_USER:pulseops}",
    "spring.datasource.password=${DATABASE_TEST_PASSWORD}",
    "pulseops.jwt-key=27QJsnfWrRdpnq3OSqkiKkjm1G0fMdtHn5D+qj7X9fI=",
    "pulseops.polling-delay=3600000"
})
@AutoConfigureMockMvc
class WorkspaceIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient db;
    @Autowired Monitoring monitoring;
    @MockitoBean Probe probe;

    @Test
    void signsInAndIsolatesWorkspacesThroughoutIncidentLifecycle() throws Exception {
        String slug = "test-" + UUID.randomUUID().toString().substring(0, 8);
        String alpha = register(slug + "-a");
        String beta = register(slug + "-b");
        String operatorEmail = "operator@example.test";
        mvc.perform(get("/api/dashboard")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/dashboard").header("Authorization", bearer("broken.token.value")))
            .andExpect(status().isUnauthorized());
        postJson("/api/auth/login", null, credentials(slug + "-a", "owner@example.test", "incorrect-test-password"))
            .andExpect(status().isUnauthorized());
        postJson("/api/auth/members", alpha, Map.of("email", operatorEmail, "password", "valid-test-password"))
            .andExpect(status().isCreated());
        String operator = field(postJson("/api/auth/login", null, credentials(slug + "-a", operatorEmail, "valid-test-password"))
            .andExpect(status().isOk()), "token");
        postJson("/api/auth/members", operator, Map.of("email", "other@example.test", "password", "valid-test-password"))
            .andExpect(status().isForbidden());

        String url = "https://example.com/health";
        postJson("/api/monitors", alpha, Map.of("name", "Private target", "url", "http://127.0.0.1/"))
            .andExpect(status().isBadRequest());
        String monitor = field(postJson("/api/monitors", alpha, Map.of("name", "Test endpoint", "url", url))
            .andExpect(status().isCreated()), "id");
        mvc.perform(delete("/api/monitors/" + monitor).header("Authorization", bearer(beta))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/monitors/" + monitor).header("Authorization", bearer(operator))).andExpect(status().isForbidden());
        dashboard(beta).andExpect(jsonPath("$.monitors").isEmpty());

        when(probe.check(url)).thenReturn(new Probe.Result(false, 30, 503), new Probe.Result(false, 40, 503),
            new Probe.Result(false, 35, 503), new Probe.Result(true, 20, 200));
        monitoring.poll();
        dashboard(alpha).andExpect(jsonPath("$.incidents").isEmpty());
        rerun(monitor);
        rerun(monitor);
        ResultActions open = dashboard(alpha).andExpect(jsonPath("$.incidents.length()").value(1))
            .andExpect(jsonPath("$.incidents[0].state").value("OPEN"));
        String incident = json.readTree(open.andReturn().getResponse().getContentAsString()).at("/incidents/0/id").asText();
        String acknowledge = "/api/incidents/" + incident + "/acknowledge";
        postJson(acknowledge, beta, null).andExpect(status().isNotFound());
        postJson(acknowledge, operator, null).andExpect(status().isNoContent());
        postJson(acknowledge, operator, null).andExpect(status().isNoContent());
        dashboard(alpha).andExpect(jsonPath("$.incidents[0].state").value("ACKNOWLEDGED"));
        rerun(monitor);
        dashboard(alpha).andExpect(jsonPath("$.monitors[0].state").value("UP"))
            .andExpect(jsonPath("$.incidents[0].state").value("RESOLVED"))
            .andExpect(jsonPath("$.incidents[0].resolvedAt").isNotEmpty())
            .andExpect(jsonPath("$.hours[0].checks").isNumber());
        postJson(acknowledge, alpha, null).andExpect(status().isConflict());
        dashboard(beta).andExpect(jsonPath("$.incidents").isEmpty()).andExpect(jsonPath("$.hours").isEmpty());
        mvc.perform(delete("/api/monitors/" + monitor).header("Authorization", bearer(alpha))).andExpect(status().isNoContent());
        dashboard(alpha).andExpect(jsonPath("$.incidents").isEmpty());
        assertThat(db.sql("select count(*) from check_result where monitor_id = ?")
            .param(UUID.fromString(monitor)).query(Integer.class).single()).isZero();
    }

    private void rerun(String monitor) throws Exception {
        db.sql("update monitor set next_check = now() where id = ?").param(UUID.fromString(monitor)).update();
        monitoring.poll();
    }

    private String register(String slug) throws Exception {
        return field(postJson("/api/auth/register", null, credentials(slug, "owner@example.test", "valid-test-password"))
            .andExpect(status().isCreated()), "token");
    }

    private static Map<String, String> credentials(String workspace, String email, String password) {
        return Map.of("workspace", workspace, "email", email, "password", password);
    }

    private ResultActions dashboard(String token) throws Exception {
        return mvc.perform(get("/api/dashboard").header("Authorization", bearer(token))).andExpect(status().isOk());
    }

    private ResultActions postJson(String path, String token, Object payload) throws Exception {
        var request = post(path);
        if (token != null) request.header("Authorization", bearer(token));
        if (payload != null) request.contentType("application/json").content(json.writeValueAsString(payload));
        return mvc.perform(request);
    }

    private String field(ResultActions result, String name) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).get(name).asText();
    }

    private static String bearer(String token) { return "Bearer " + token; }
}
