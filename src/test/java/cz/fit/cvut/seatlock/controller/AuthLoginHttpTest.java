package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.repository.UserRepository;
import cz.fit.cvut.seatlock.security.JWTUtils;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import cz.fit.cvut.seatlock.security.SeatlockUserDetailsService;
import cz.fit.cvut.seatlock.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuthLoginHttpTest {

    private SeatlockUserDetailsService users;
    private PasswordEncoder passwords;
    private MockMvc mvc;
    private JWTUtils jwt;
    private static final String BODY = """
            {"email":"test@example.com","password":"example-password"}
            """;

    @BeforeEach
    void setUp() {
        users = mock(SeatlockUserDetailsService.class);
        passwords = mock(PasswordEncoder.class);
        jwt = mock(JWTUtils.class);
        var auth = new AuthService(mock(UserRepository.class), users, jwt, passwords);
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(auth, jwt))
                .setControllerAdvice(new GlobalRestExceptionHandler()).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/auth/login", "/api/auth/login-token"})
    void unknownEmailReturns401WithoutCookie(String path) throws Exception {
        when(users.loadUserByUsername("test@example.com")).thenThrow(new UsernameNotFoundException("User not found"));

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Invalid credentials"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        verifyNoInteractions(jwt);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/auth/login", "/api/auth/login-token"})
    void wrongPasswordReturnsTheSame401(String path) throws Exception {
        var user = new SeatlockUserDetails(UUID.randomUUID(), "test@example.com", "stored-hash", List.of());
        when(users.loadUserByUsername("test@example.com")).thenReturn(user);
        when(passwords.matches("example-password", "stored-hash")).thenReturn(false);

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Invalid credentials"))
                .andExpect(header().doesNotExist("Set-Cookie"));
        verifyNoInteractions(jwt);
    }
}
