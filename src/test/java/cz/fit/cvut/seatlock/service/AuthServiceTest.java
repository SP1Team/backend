package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.LoginRequest;
import cz.fit.cvut.seatlock.dto.RegisterRequest;
import cz.fit.cvut.seatlock.exception.InvalidCredentialsException;
import cz.fit.cvut.seatlock.exception.UserAlreadyExistsException;
import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.repository.UserRepository;
import cz.fit.cvut.seatlock.security.JWTUtils;
import cz.fit.cvut.seatlock.security.SeatlockUserDetails;
import cz.fit.cvut.seatlock.security.SeatlockUserDetailsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AuthServiceTest {

    private SeatlockUserDetailsService users;
    private PasswordEncoder passwords;
    private JWTUtils jwt;
    private AuthService auth;
    private UserRepository repository;
    private final LoginRequest login = new LoginRequest("test@example.com", "example-password");
    private final SeatlockUserDetails user = new SeatlockUserDetails(UUID.randomUUID(), "test@example.com",
            "stored-hash", List.of());

    @BeforeEach
    void setUp() {
        users = mock(SeatlockUserDetailsService.class);
        passwords = mock(PasswordEncoder.class);
        jwt = mock(JWTUtils.class);
        repository = mock(UserRepository.class);
        auth = new AuthService(repository, users, jwt, passwords);
    }

    @Test
    void unknownEmailIsInvalidCredentials() {
        when(users.loadUserByUsername(login.email())).thenThrow(new UsernameNotFoundException("User not found"));

        assertThatThrownBy(() -> auth.login(login)).isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid credentials");
        verifyNoInteractions(jwt);
    }

    @Test
    void wrongPasswordHasTheSameError() {
        when(users.loadUserByUsername(login.email())).thenReturn(user);
        when(passwords.matches(login.password(), user.getPassword())).thenReturn(false);

        assertThatThrownBy(() -> auth.login(login)).isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid credentials");
        verifyNoInteractions(jwt);
    }

    @Test
    void validCredentialsStillIssueAToken() {
        when(users.loadUserByUsername(login.email())).thenReturn(user);
        when(passwords.matches(login.password(), user.getPassword())).thenReturn(true);
        when(jwt.generateToken(user)).thenReturn("test-token");

        assertThat(auth.login(login)).isEqualTo("test-token");
    }

    @Test
    void databaseFailuresAreNotReportedAsWrongCredentials() {
        var failure = new IllegalStateException("Database unavailable");
        when(users.loadUserByUsername(login.email())).thenThrow(failure);

        assertThatThrownBy(() -> auth.login(login)).isSameAs(failure);
        verifyNoInteractions(jwt);
    }

    @ParameterizedTest
    @ValueSource(strings = {"uq_app_user_email", "uq_app_user_phone_number"})
    void duplicateRegistrationBecomesAConflict(String constraint) {
        when(repository.save(any())).thenThrow(new DuplicateKeyException("duplicate key: " + constraint));

        assertThatThrownBy(() -> auth.register(registration()))
                .isInstanceOf(UserAlreadyExistsException.class)
                .hasMessage("User with this email or phone number already exists");
    }

    @Test
    void otherIntegrityFailuresAreNotMisreportedAsDuplicates() {
        var failure = new DataIntegrityViolationException("not-null constraint violation");
        when(repository.save(any())).thenThrow(failure);

        assertThatThrownBy(() -> auth.register(registration())).isSameAs(failure);
    }

    @Test
    void newRegistrationStillSavesEncodedPasswordAndCustomerRole() {
        when(passwords.encode("example-password")).thenReturn("encoded-password");

        auth.register(registration());

        var saved = ArgumentCaptor.forClass(User.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo("test@example.com");
        assertThat(saved.getValue().getPassword()).isEqualTo("encoded-password");
        assertThat(saved.getValue().getRole()).isEqualTo(Role.ROLE_CUSTOMER);
    }

    private RegisterRequest registration() {
        return new RegisterRequest("test@example.com", "example-password", "Test", "User", "+420", "123456789");
    }
}
