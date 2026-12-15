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
@WebMvcTest(WaitingListController.class)
@Import({SecurityConfig.class,JWTAuthenticationFilter.class,JWTUtils.class})
@TestPropertySource(properties="security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
class WaitingListHttpTest {
 @Autowired MockMvc mvc;@Autowired JWTUtils jwt;
 @MockitoBean WaitingListService service;@MockitoBean SeatlockUserDetailsService users;
 final UUID user=UUID.randomUUID(),event=UUID.randomUUID();
 Cookie cookie(){var p=new SeatlockUserDetails(user,"waiting@example.invalid","unused",List.of(Role.ROLE_CUSTOMER),false);when(users.loadUserByUsername(p.getUsername())).thenReturn(p);return new Cookie("accessToken",jwt.generateToken(p));}
 @Test void publicStateIsAnonymousButMutationsAndMineAreProtected()throws Exception{
  mvc.perform(get("/api/activities/{id}/waiting-list",event)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));verify(service).state(null,event);
  mvc.perform(post("/api/activities/{id}/waiting-list",event)).andExpect(status().isUnauthorized());
  mvc.perform(delete("/api/activities/{id}/waiting-list",event)).andExpect(status().isUnauthorized());
  mvc.perform(get("/api/waiting-list")).andExpect(status().isUnauthorized());verifyNoMoreInteractions(service);
 }
 @Test void clientCannotChooseAnotherPrincipal()throws Exception{
  var c=cookie();when(service.mine(user,2,5)).thenReturn(new WaitingListPage(List.of(),12,3,2,5));
  mvc.perform(get("/api/waiting-list").cookie(c).param("page","2").param("size","5").param("userId",UUID.randomUUID().toString())).andExpect(status().isOk()).andExpect(jsonPath("$.totalPages").value(3));
  mvc.perform(post("/api/activities/{id}/waiting-list",event).cookie(c)).andExpect(status().isOk());verify(service).join(user,event);
  mvc.perform(delete("/api/activities/{id}/waiting-list",event).cookie(c)).andExpect(status().isOk());verify(service).leave(user,event);
 }
}
