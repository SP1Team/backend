package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.repository.UserRepository;
import cz.fit.cvut.seatlock.security.JWTUtils;
import cz.fit.cvut.seatlock.security.SeatlockUserDetailsService;
import cz.fit.cvut.seatlock.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuthRegistrationHttpTest {

    private UserRepository repository;
    private MockMvc mvc;
    private static final String BODY = """
            {"email":"test@example.com","password":"example-password","name":"Test","surname":"User",
             "countryCode":"+420","phoneNumber":"777123456"}
            """;

    @BeforeEach
    void setUp() {
        repository = mock(UserRepository.class);
        var jwt = mock(JWTUtils.class);
        var auth = new AuthService(repository, mock(SeatlockUserDetailsService.class), jwt, mock(PasswordEncoder.class));
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(auth, jwt))
                .setControllerAdvice(new GlobalRestExceptionHandler()).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"uq_app_user_email", "uq_app_user_phone_number"})
    void duplicateRegistrationReturns409(String constraint) throws Exception {
        when(repository.save(any())).thenThrow(new DuplicateKeyException("duplicate key: " + constraint));

        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("User with this email or phone number already exists"))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void newRegistrationStillReturns201() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated());
    }

    @ParameterizedTest
    @ValueSource(strings = {"7771", "77712345", "7771234560", "777123456789012", "7771234567890123",
            "000000000", "123456789", "420777123456", "77712345a", "777 123 456", ""})
    void invalidCzechNumberReturns400WithoutSavingUser(String phoneNumber) throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("777123456", phoneNumber)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.phoneNumber").isNotEmpty());

        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @CsvSource({"+999,777123456", "+4207,77123456", "+042,777123456", "0,777123456",
            "+42,0777123456", "+1,777123456", "+44,07911123456"})
    void invalidCallingCodeOrNumberCombinationReturns400(String countryCode, String phoneNumber) throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("+420", countryCode).replace("777123456", phoneNumber)))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @CsvSource({"+420,777123456", "420,777123456", "+421,901123456", "+44,7911123456", "+1,2025550123"})
    void validInternationalNumberReturns201(String countryCode, String phoneNumber) throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("+420", countryCode).replace("777123456", phoneNumber)))
                .andExpect(status().isCreated());
    }

    @Test
    void missingPhoneNumberReturns400WithoutSavingUser() throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("\"777123456\"", "null")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.phoneNumber").value("Phone number must not be blank"));

        verifyNoInteractions(repository);
    }
}
