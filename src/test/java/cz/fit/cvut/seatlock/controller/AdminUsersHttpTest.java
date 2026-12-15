package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.dto.AdminUserResponse;
import cz.fit.cvut.seatlock.exception.UserAlreadyExistsException;
import cz.fit.cvut.seatlock.repository.AdminUserRepository;
import cz.fit.cvut.seatlock.security.*;
import cz.fit.cvut.seatlock.service.AdminUserService;
import cz.fit.cvut.seatlock.service.AuthService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AdminUserController.class)
@Import({SecurityConfig.class, JWTAuthenticationFilter.class, JWTUtils.class, AdminUserService.class})
@TestPropertySource(properties = "security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
class AdminUsersHttpTest {
    private static final UUID ADMIN_ID = UUID.randomUUID();
    private static final UUID TARGET_ID = UUID.randomUUID();
    private static final String BODY = """
            {"email":"new@example.com","password":"example-password","name":"New","surname":"User",
             "countryCode":"+420","phoneNumber":"777123456"}
            """;
    private static final SeatlockUserDetails ADMIN = principal(ADMIN_ID, Role.ROLE_ADMIN);

    @Autowired MockMvc mvc;
    @Autowired JWTUtils jwt;
    @MockitoBean AdminUserRepository repository;
    @MockitoBean AuthService auth;
    @MockitoBean cz.fit.cvut.seatlock.service.UserModerationService moderation;
    @MockitoBean cz.fit.cvut.seatlock.service.RestrictionSyncService synchronization;
    @MockitoBean SeatlockUserDetailsService users;

    @BeforeEach
    void setUp() {
        when(repository.findPage(0, 20, "", "ALL")).thenReturn(List.of());
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "POST", "DELETE"})
    void guestCannotReadCreateOrDelete(String method) throws Exception {
        mvc.perform(request(method))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verifyNoInteractions(repository, auth);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_CUSTOMER", "ROLE_ORGANIZATION"})
    void nonAdminCannotReadCreateOrDelete(String role) throws Exception {
        for (String method : List.of("GET", "POST", "DELETE")) {
            mvc.perform(request(method).with(user(principal(UUID.randomUUID(), Role.valueOf(role)))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        verifyNoInteractions(repository, auth);
    }

    @Test
    void adminGetsOnlyMinimalFieldsAndSearchIsNormalized() throws Exception {
        when(repository.count("alice", "ALL")).thenReturn(1L);
        when(repository.findPage(0, 20, "alice", "ALL")).thenReturn(List.of(target(Role.ROLE_CUSTOMER)));

        mvc.perform(get("/api/admin/users").param("q", "  alice  ").with(user(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(TARGET_ID.toString()))
                .andExpect(jsonPath("$.items[0].role").value("ROLE_CUSTOMER"))
                .andExpect(jsonPath("$.items[0].password").doesNotExist())
                .andExpect(jsonPath("$.items[0].phoneNumber").doesNotExist())
                .andExpect(jsonPath("$.items[0].countryCode").doesNotExist())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"page=-1", "size=0", "size=101", "page=2147483647", "page=abc", "size=abc"})
    void invalidPagingIs400(String query) throws Exception {
        mvc.perform(get("/api/admin/users?" + query).with(user(ADMIN)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(repository);
    }

    @Test
    void searchIsBounded() throws Exception {
        mvc.perform(get("/api/admin/users").param("q", "a".repeat(256)).with(user(ADMIN)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(repository);
    }

    @Test
    void registrationUsesExistingServiceWithoutReplacingAdminSession() throws Exception {
        mvc.perform(post("/api/admin/users").with(user(ADMIN)).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(content().string(""));
        verify(auth).register(any());
    }

    @Test
    void invalidRegistrationUsesTheExistingFieldErrors() throws Exception {
        mvc.perform(post("/api/admin/users").with(user(ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("777123456", "000000000")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.phoneNumber").isNotEmpty());
        verifyNoInteractions(auth);
    }

    @Test
    void duplicateRegistrationIs409() throws Exception {
        doThrow(new UserAlreadyExistsException("User with this email or phone number already exists"))
                .when(auth).register(any());
        mvc.perform(post("/api/admin/users").with(user(ADMIN)).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("User with this email or phone number already exists"))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void deletionRejectsSelfAdminsOrdersAndUnknownIds() throws Exception {
        mvc.perform(delete("/api/admin/users/{id}", ADMIN_ID).with(user(ADMIN)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SELF_DELETE_FORBIDDEN"));

        when(repository.findByIdForUpdate(TARGET_ID)).thenReturn(Optional.of(target(Role.ROLE_ADMIN)));
        mvc.perform(delete("/api/admin/users/{id}", TARGET_ID).with(user(ADMIN)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ADMIN_DELETE_FORBIDDEN"));

        when(repository.findByIdForUpdate(TARGET_ID)).thenReturn(Optional.of(target(Role.ROLE_CUSTOMER)));
        when(repository.hasOrders(TARGET_ID)).thenReturn(true);
        mvc.perform(delete("/api/admin/users/{id}", TARGET_ID).with(user(ADMIN)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USER_HAS_ORDERS"));

        when(repository.findByIdForUpdate(TARGET_ID)).thenReturn(Optional.empty());
        mvc.perform(delete("/api/admin/users/{id}", TARGET_ID).with(user(ADMIN)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        verify(repository, never()).deleteFavorites(any());
        verify(repository, never()).delete(any());
    }

    @Test
    void deletionSuccessIs204AndInvalidIdIs400() throws Exception {
        when(repository.findByIdForUpdate(TARGET_ID)).thenReturn(Optional.of(target(Role.ROLE_CUSTOMER)));
        when(repository.delete(TARGET_ID)).thenReturn(true);
        mvc.perform(delete("/api/admin/users/{id}", TARGET_ID).with(user(ADMIN)))
                .andExpect(status().isNoContent());
        verify(repository).deleteFavorites(TARGET_ID);

        mvc.perform(delete("/api/admin/users/not-a-uuid").with(user(ADMIN)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void validTokenWorksButDeletedOrReRegisteredAccountCannotReuseItsToken() throws Exception {
        String oldToken = jwt.generateToken(ADMIN);
        when(users.loadUserByUsername(ADMIN.getUsername())).thenReturn(ADMIN);
        mvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + oldToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/users").cookie(new Cookie("accessToken", oldToken)))
                .andExpect(status().isOk());

        when(users.loadUserByUsername(ADMIN.getUsername())).thenThrow(new UsernameNotFoundException("User not found"));
        mvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + oldToken))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get("/api/admin/users").cookie(new Cookie("accessToken", oldToken)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        var newAccount = principal(UUID.randomUUID(), Role.ROLE_ADMIN);
        doReturn(newAccount).when(users).loadUserByUsername(ADMIN.getUsername());
        mvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + oldToken))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + jwt.generateToken(newAccount)))
                .andExpect(status().isOk());
    }

    @Test
    void tokenWithoutAccountIdRequiresANewLogin() throws Exception {
        when(users.loadUserByUsername(ADMIN.getUsername())).thenReturn(ADMIN);
        var legacyPrincipal = org.springframework.security.core.userdetails.User
                .withUsername(ADMIN.getUsername()).password("unused").roles("ADMIN").build();
        mvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + jwt.generateToken(legacyPrincipal)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        verifyNoInteractions(repository);
    }

    @Test
    void moderationRoutesValidateReasonsAndExposePendingWithoutLeakingReason() throws Exception {
        var result = new cz.fit.cvut.seatlock.dto.ModerationResult(TARGET_ID, "BANNED", 1, true);
        when(synchronization.deliver(TARGET_ID)).thenReturn(result);
        mvc.perform(post("/api/admin/users/{id}/ban", TARGET_ID).with(user(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Internal reason\",\"expectedVersion\":0}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("BANNED"))
                .andExpect(jsonPath("$.synchronizationPending").value(true)).andExpect(jsonPath("$.reason").doesNotExist());
        verify(moderation).change(ADMIN_ID, TARGET_ID, true, "Internal reason", 0);
        mvc.perform(post("/api/admin/users/{id}/ban", TARGET_ID).with(user(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\" \" ,\"expectedVersion\":0}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.reason").isNotEmpty());
        mvc.perform(post("/api/admin/users/{id}/unban", TARGET_ID).with(user(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.expectedVersion").isNotEmpty());
        when(synchronization.deliver(TARGET_ID)).thenReturn(new cz.fit.cvut.seatlock.dto.ModerationResult(TARGET_ID,"ACTIVE",2,false));
        mvc.perform(post("/api/admin/users/{id}/unban", TARGET_ID).with(user(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void moderationRoutesAreAdminOnlyAndFilterIsValidated() throws Exception {
        for (String action : List.of("ban", "unban")) {
            mvc.perform(post("/api/admin/users/{id}/" + action, TARGET_ID).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(post("/api/admin/users/{id}/" + action, TARGET_ID).with(user(principal(UUID.randomUUID(),Role.ROLE_CUSTOMER)))
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/admin/users/{id}/moderation",TARGET_ID)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/users").param("status","unknown").with(user(ADMIN)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(moderation);
    }

    private MockHttpServletRequestBuilder request(String method) {
        return switch (method) {
            case "POST" -> post("/api/admin/users").contentType(MediaType.APPLICATION_JSON).content(BODY);
            case "DELETE" -> delete("/api/admin/users/{id}", TARGET_ID);
            default -> get("/api/admin/users");
        };
    }

    private static SeatlockUserDetails principal(UUID id, Role role) {
        return new SeatlockUserDetails(id, "admin@example.com", "unused-test-hash", List.of(role));
    }

    private AdminUserResponse target(Role role) {
        return new AdminUserResponse(TARGET_ID, "alice@example.com", "Alice", "User", role.name());
    }
}
