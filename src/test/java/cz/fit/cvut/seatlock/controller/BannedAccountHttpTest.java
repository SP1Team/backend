package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.repository.UserRepository;
import cz.fit.cvut.seatlock.security.*;
import cz.fit.cvut.seatlock.service.AuthService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class,JWTAuthenticationFilter.class,JWTUtils.class,AuthService.class})
@TestPropertySource(properties="security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
class BannedAccountHttpTest {
    @Autowired MockMvc mvc;
    @Autowired JWTUtils jwt;
    @Autowired PasswordEncoder passwords;
    @MockitoBean UserRepository repository;
    @MockitoBean SeatlockUserDetailsService users;

    @Test void bannedAccountCanLogInButCannotGetAReservationToken() throws Exception {
        var principal=new SeatlockUserDetails(UUID.randomUUID(),"banned@example.invalid",passwords.encode("example-password"),List.of(Role.ROLE_CUSTOMER),true);
        when(users.loadUserByUsername(principal.getUsername())).thenReturn(principal);
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"banned@example.invalid\",\"password\":\"example-password\"}"))
                .andExpect(status().isOk()).andExpect(cookie().exists("accessToken"));
        mvc.perform(post("/api/auth/ws-token").header("Authorization","Bearer "+jwt.generateToken(principal)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_BANNED"))
                .andExpect(jsonPath("$.error").value("Account is banned")).andExpect(jsonPath("$.reason").doesNotExist());
    }
}
