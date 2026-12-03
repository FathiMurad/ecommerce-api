package com.ecommerce.api.controller;

import com.ecommerce.api.dto.request.LoginRequest;
import com.ecommerce.api.dto.request.RegisterRequest;
import com.ecommerce.api.entity.User;
import com.ecommerce.api.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests verifying customer registration, authentication, duplicate email handling, and deactivated account rejection.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AuthControllerIntegrationTest {

    private static final String AUTH_REGISTER_URL = "/api/auth/register";
    private static final String AUTH_LOGIN_URL = "/api/auth/login";
    private static final String MY_ORDERS_URL = "/api/orders/my-orders";

    private static final String HEADER_AUTHORIZATION = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private static final String FIELD_TOKEN = "token";
    private static final String DEFAULT_TEST_PASSWORD = "Password@123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Value("${app.init.admin.email}")
    private String adminEmail;

    @Value("${app.init.admin.password}")
    private String adminPassword;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private RegisterRequest buildRegisterRequest(String firstName, String lastName, String email) {
        return RegisterRequest.builder()
                .firstName(firstName)
                .lastName(lastName)
                .email(email)
                .password(DEFAULT_TEST_PASSWORD)
                .build();
    }

    private String registerAndGetToken(RegisterRequest registerRequest) throws Exception {
        MvcResult result = mockMvc.perform(post(AUTH_REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path(FIELD_TOKEN)
                .asText();
    }

    @Test
    @DisplayName("Should successfully register a new customer and return JWT token")
    void shouldRegisterNewCustomerAndReturnJwtToken() throws Exception {
        RegisterRequest registerRequest = buildRegisterRequest("Test", "Customer", "test.customer@example.com");

        mockMvc.perform(post(AUTH_REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$." + FIELD_TOKEN).isString())
                .andExpect(jsonPath("$." + FIELD_TOKEN).isNotEmpty());
    }

    @Test
    @DisplayName("Registration: Rejects duplicate email with 409 Conflict and generic message")
    void shouldRejectDuplicateEmailWith409Conflict() throws Exception {
        RegisterRequest initialRequest = buildRegisterRequest("First", "User", "duplicate.test@example.com");

        mockMvc.perform(post(AUTH_REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(initialRequest)))
                .andExpect(status().isCreated());

        mockMvc.perform(post(AUTH_REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(initialRequest)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value("Registration could not be completed with the provided details."))
                .andExpect(jsonPath("$.timestamp").isString());
    }

    @Test
    @DisplayName("Security: Access with valid JWT token of deactivated user is rejected with 401 Unauthorized")
    void shouldRejectTokenOfDeactivatedUserWith401Unauthorized() throws Exception {
        String email = "deactivated.check@example.com";
        String token = registerAndGetToken(buildRegisterRequest("Active", "User", email));

        // 1. Verify token works while user is active
        mockMvc.perform(get(MY_ORDERS_URL)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + token))
                .andExpect(status().isOk());

        // 2. Deactivate user and flush immediately to DB
        User user = userRepository.findByEmail(email).orElseThrow();
        user.setActive(false);
        userRepository.saveAndFlush(user);

        // 3. Same token must now be rejected with 401 Unauthorized
        mockMvc.perform(get(MY_ORDERS_URL)
                        .header(HEADER_AUTHORIZATION, BEARER_PREFIX + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.timestamp").isString());
    }

    @Test
    @DisplayName("Should successfully login seeded Admin and return JWT token")
    void shouldLoginSeededAdminAndReturnJwtToken() throws Exception {
        LoginRequest loginRequest = LoginRequest.builder()
                .email(adminEmail)
                .password(adminPassword)
                .build();

        mockMvc.perform(post(AUTH_LOGIN_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$." + FIELD_TOKEN).isString())
                .andExpect(jsonPath("$." + FIELD_TOKEN).isNotEmpty());
    }

    @Test
    @DisplayName("Should reject login with bad credentials")
    void shouldRejectLoginWithInvalidCredentials() throws Exception {
        LoginRequest loginRequest = LoginRequest.builder()
                .email(adminEmail)
                .password("InvalidPassword123!")
                .build();

        mockMvc.perform(post(AUTH_LOGIN_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").value("Invalid email or password."))
                .andExpect(jsonPath("$.timestamp").isString());
    }
}
