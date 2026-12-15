package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.security.*;
import cz.fit.cvut.seatlock.service.*;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(NotificationController.class)
@Import({SecurityConfig.class,JWTAuthenticationFilter.class,JWTUtils.class,NotificationStream.class})
@TestPropertySource(properties="security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
class NotificationHttpTest {
    @Autowired MockMvc mvc;
    @Autowired JWTUtils jwt;
    @Autowired NotificationStream stream;
    @MockitoBean NotificationService service;
    @MockitoBean SeatlockUserDetailsService users;
    final UUID user=UUID.randomUUID();
    Cookie cookie() {
        var principal=new SeatlockUserDetails(user,"notification@example.invalid","unused",List.of(Role.ROLE_CUSTOMER),false);
        when(users.loadUserByUsername(principal.getUsername())).thenReturn(principal);
        return new Cookie("accessToken",jwt.generateToken(principal));
    }
    @Test void allEndpointsRequireAuthentication() throws Exception {
        for(String path:List.of("/api/notifications","/api/notifications/unread-count","/api/notifications/stream"))
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(patch("/api/notifications/read-all")).andExpect(status().isUnauthorized());
        mvc.perform(patch("/api/notifications/{id}/read",UUID.randomUUID())).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }
    @Test void cookieAuthenticationPrivateCachePagingAndReadPrincipalAreCorrect() throws Exception {
        var cookie=cookie();var id=UUID.randomUUID();
        when(service.history(user,2,5)).thenReturn(new NotificationPage(List.of(),12,3,2,5,7,"12:7"));
        when(service.read(user,id)).thenReturn(new NotificationState(6,"12:6"));
        when(service.readAll(user)).thenReturn(new NotificationState(0,"12:0"));
        mvc.perform(get("/api/notifications").cookie(cookie).param("page","2").param("size","5").param("userId",UUID.randomUUID().toString()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"))
                .andExpect(jsonPath("$.unreadCount").value(7)).andExpect(jsonPath("$.totalPages").value(3));
        mvc.perform(patch("/api/notifications/{id}/read",id).cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(6));
        mvc.perform(patch("/api/notifications/read-all").cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(0));
        verify(service).read(user,id);verify(service).readAll(user);
    }
    @Test void realSseUsesCookieCorsAndSendsAuthoritativeStateAgainAfterReconnect() throws Exception {
        var cookie=cookie();when(service.state(user)).thenReturn(new NotificationState(3,"8:3"));
        var first=mvc.perform(get("/api/notifications/stream").cookie(cookie).header("Origin","http://localhost:3000"))
                .andExpect(status().isOk()).andExpect(request().asyncStarted())
                .andExpect(header().string("Access-Control-Allow-Credentials","true"))
                .andExpect(header().string("Access-Control-Allow-Origin","http://localhost:3000"))
                .andExpect(content().contentTypeCompatibleWith("text/event-stream")).andReturn();
        org.assertj.core.api.Assertions.assertThat(first.getResponse().getContentAsString()).contains("event:notifications-changed","id:8:3","\"unreadCount\":3");
        when(service.state(user)).thenReturn(new NotificationState(2,"8:2"));stream.refresh();
        org.assertj.core.api.Assertions.assertThat(first.getResponse().getContentAsString()).contains("id:8:2");
        var second=mvc.perform(get("/api/notifications/stream").cookie(cookie).header("Last-Event-ID","8:3"))
                .andExpect(status().isOk()).andExpect(request().asyncStarted()).andReturn();
        org.assertj.core.api.Assertions.assertThat(second.getResponse().getContentAsString()).contains("id:8:2");
        mvc.perform(options("/api/notifications/read-all").header("Origin","http://localhost:3000").header("Access-Control-Request-Method","PATCH"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Methods",org.hamcrest.Matchers.containsString("PATCH")));
    }
}
