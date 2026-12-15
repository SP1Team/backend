package cz.fit.cvut.seatlock.graphql;

import cz.fit.cvut.seatlock.config.GraphQlConfig;
import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.repository.OrderRepository;
import cz.fit.cvut.seatlock.repository.UserRepository;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import cz.fit.cvut.seatlock.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.GraphQlTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@GraphQlTest(UserResolver.class)
@Import({GraphQlConfig.class, GlobalGraphQLExceptionHandler.class, UserSessionGraphQlTest.Services.class})
class UserSessionGraphQlTest {

    @Autowired
    private GraphQlTester tester;

    @MockitoBean
    private UserRepository users;
    @MockitoBean
    private OrderRepository orders;
    @MockitoBean
    private PasswordEncoder passwords;

    @BeforeEach
    void guest() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("test", "anonymousUser",
                List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void guestSessionIsNullWithoutGraphQlErrors() {
        tester.document("{me{id email}}").execute().errors().verify().path("me").valueIsNull();
        verifyNoInteractions(users);
    }

    @Test
    void signedInUserExposesStableIdAndLogoutReturnsNull() {
        UUID id = UUID.randomUUID();
        User user = new User("session@example.invalid", "unused", "Test", "User", "+420", "123456789");
        user.setId(id);
        user.setRole(Role.ROLE_CUSTOMER);
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        var principal = new SeatlockUserDetails(id, user.getEmail(), "unused", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));

        tester.document("{me{id name surname email role phone}}").execute().errors().verify()
                .path("me.id").entity(String.class).isEqualTo(id.toString())
                .path("me.email").entity(String.class).isEqualTo(user.getEmail())
                .path("me.phone").entity(String.class).isEqualTo("+420123456789");

        guest();
        tester.document("{me{id email}}").execute().errors().verify().path("me").valueIsNull();
    }

    @ParameterizedTest
    @CsvSource({
            "420, 123456789, +420123456789",
            "+420, 123456789, +420123456789",
            "39, 0012345678, +390012345678",
            "+39, 0012345678, +390012345678"
    })
    void profilePhoneIncludesCountryCodeExactlyOnePlusAndPreservesLeadingZeros(
            String countryCode, String phoneNumber, String expected) {
        User user = new User("checkout@example.invalid", "unused", "Test", "User", countryCode, phoneNumber);
        user.setId(UUID.randomUUID());
        user.setRole(Role.ROLE_CUSTOMER);
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        var principal = new SeatlockUserDetails(user.getId(), user.getEmail(), "unused", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));

        tester.document("{me{phone}}").execute().errors().verify()
                .path("me.phone").entity(String.class).isEqualTo(expected);
        org.mockito.Mockito.verify(users, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void bannedAccountRetainsProfileWithExplicitStatusAndNoInternalReason() {
        User user = new User("banned@example.invalid", "unused", "Test", "User", "420", "777123456");
        user.setId(UUID.randomUUID());user.setRole(Role.ROLE_CUSTOMER);
        user.setAccountStatus(cz.fit.cvut.seatlock.domain.enums.AccountStatus.BANNED);
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        var principal = new SeatlockUserDetails(user.getId(),user.getEmail(),"unused",List.of(Role.ROLE_CUSTOMER),true);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,principal.getAuthorities()));
        tester.document("{me{id email status}}").execute().errors().verify()
                .path("me.status").entity(String.class).isEqualTo("BANNED");
    }

    @Test
    void staleLongLivedPrincipalCannotReadAnAccountReRegisteredWithTheSameEmail() {
        var oldId=UUID.randomUUID();
        var principal=new SeatlockUserDetails(oldId,"reused@example.invalid","unused",List.of(Role.ROLE_CUSTOMER));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,principal.getAuthorities()));
        tester.document("{me{id email status}}").execute().errors().verify().path("me").valueIsNull();
        org.mockito.Mockito.verify(users, org.mockito.Mockito.never()).findUserByEmail(org.mockito.ArgumentMatchers.any());
    }

    @TestConfiguration
    static class Services {
        @Bean
        UserService userService(UserRepository users, OrderRepository orders, PasswordEncoder passwords) {
            return new UserService(users, orders, passwords);
        }
    }
}
