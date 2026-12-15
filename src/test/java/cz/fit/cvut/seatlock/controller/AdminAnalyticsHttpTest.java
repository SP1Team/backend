package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.security.*;
import cz.fit.cvut.seatlock.service.AdminAnalyticsService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.time.LocalDate;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AdminAnalyticsController.class)
@Import({SecurityConfig.class,JWTAuthenticationFilter.class,JWTUtils.class})
@TestPropertySource(properties="security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
class AdminAnalyticsHttpTest {
    @Autowired MockMvc mvc; @Autowired JWTUtils jwt;
    @MockitoBean AdminAnalyticsService service; @MockitoBean SeatlockUserDetailsService users;
    Cookie cookie(Role role) {
        var p=new SeatlockUserDetails(UUID.randomUUID(),role+"@example.invalid","unused",List.of(role),false);
        when(users.loadUserByUsername(p.getUsername())).thenReturn(p);
        return new Cookie("accessToken",jwt.generateToken(p));
    }
    @Test void onlyAdministratorCanReadNoOtherRoleOrGuestCanReachAnalytics() throws Exception {
        mvc.perform(get("/api/admin/analytics")).andExpect(status().isUnauthorized());
        for (var role:List.of(Role.ROLE_CUSTOMER,Role.ROLE_ORGANIZATION))
            mvc.perform(get("/api/admin/analytics").cookie(cookie(role))).andExpect(status().isForbidden());
        verifyNoInteractions(service);
        mvc.perform(get("/api/admin/analytics").cookie(cookie(Role.ROLE_ADMIN)).param("from","2026-03-29").param("to","2026-03-29"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store, private"));
        verify(service).get(LocalDate.of(2026,3,29),LocalDate.of(2026,3,29));
    }
    @Test void malformedDatesAndUntrustedQueryCannotBroadenAccess() throws Exception {
        mvc.perform(get("/api/admin/analytics").cookie(cookie(Role.ROLE_ADMIN)).param("from","2026-02-30").param("to","2026-03-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/analytics").cookie(cookie(Role.ROLE_CUSTOMER)).param("role","ADMIN").param("from","bad"))
                .andExpect(status().isForbidden()); verifyNoInteractions(service);
    }
}
