package com.dndprep;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

class AuthFlowIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void providersEndpointExposesDevLoginOnlyInTestProfile() throws Exception {
        mockMvc.perform(get("/api/v1/auth/providers"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.google").value(false))
            .andExpect(jsonPath("$.discord").value(false))
            .andExpect(jsonPath("$.devLogin").value(true));
    }

    @Test
    void unauthenticatedMeReturnsProblemJson401() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void devLoginCreatesSessionReusesUserAcrossLoginsAndLogoutInvalidatesIt() throws Exception {
        Cookie csrf = fetchCsrfCookie();

        MvcResult firstLogin = mockMvc.perform(post("/api/v1/auth/dev-login")
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"gm_alex\",\"displayName\":\"Master Alex\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.displayName").value("Master Alex"))
            .andExpect(jsonPath("$.role").value("USER"))
            .andReturn();

        String firstUserId = com.jayway.jsonpath.JsonPath.read(
            firstLogin.getResponse().getContentAsString(),
            "$.id"
        ).toString();
        Cookie firstSession = firstLogin.getResponse().getCookie("DNDPREP_SESSION");
        assertThat(firstSession).isNotNull();
        assertThat(firstSession.isHttpOnly()).isTrue();
        assertThat(firstSession.getSecure()).isFalse();
        assertThat(firstSession.getAttribute("SameSite")).isEqualTo("Lax");

        mockMvc.perform(get("/api/v1/auth/me").cookie(firstSession, csrf))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(firstUserId))
            .andExpect(jsonPath("$.displayName").value("Master Alex"));

        // Second login with the same dev handle must update the existing user, not create a duplicate.
        MvcResult secondLogin = mockMvc.perform(post("/api/v1/auth/dev-login")
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"gm_alex\",\"displayName\":\"Master Alex II\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(firstUserId))
            .andExpect(jsonPath("$.displayName").value("Master Alex II"))
            .andReturn();

        Cookie secondSession = secondLogin.getResponse().getCookie("DNDPREP_SESSION");
        assertThat(secondSession).isNotNull();

        mockMvc.perform(get("/api/v1/auth/me").cookie(secondSession, csrf))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(firstUserId))
            .andExpect(jsonPath("$.displayName").value("Master Alex II"));

        mockMvc.perform(post("/api/v1/auth/logout")
                .cookie(secondSession, csrf)
                .header("X-XSRF-TOKEN", csrf.getValue()))
            .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/auth/me").cookie(secondSession))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void devLoginWithoutCsrfTokenIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/auth/dev-login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"gm_no_csrf\"}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void invalidDevLoginPayloadReturnsValidationProblem() throws Exception {
        Cookie csrf = fetchCsrfCookie();
        mockMvc.perform(post("/api/v1/auth/dev-login")
                .cookie(csrf)
                .header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"a\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors.username").exists());
    }

    private Cookie fetchCsrfCookie() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/auth/providers"))
            .andExpect(status().isOk())
            .andReturn();
        Cookie csrf = result.getResponse().getCookie("XSRF-TOKEN");
        assertThat(csrf).isNotNull();
        return csrf;
    }
}
