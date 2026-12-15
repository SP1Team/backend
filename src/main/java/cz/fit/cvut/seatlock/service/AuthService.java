package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.dto.LoginRequest;
import cz.fit.cvut.seatlock.dto.RegisterRequest;
import cz.fit.cvut.seatlock.exception.InvalidCredentialsException;
import cz.fit.cvut.seatlock.exception.UserAlreadyExistsException;
import cz.fit.cvut.seatlock.repository.UserRepository;
import cz.fit.cvut.seatlock.security.JWTUtils;
import cz.fit.cvut.seatlock.security.SeatlockUserDetailsService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class AuthService {
    private final UserRepository userRepository;
    private final SeatlockUserDetailsService seatlockUserDetailsService;
    private final JWTUtils jwtUtils;
    private final PasswordEncoder passwordEncoder;

    @Transactional
    public void register(RegisterRequest registerRequest){
        try{
            User newUser = new User(registerRequest.email(),
                    passwordEncoder.encode(registerRequest.password()),
                    registerRequest.name(),
                    registerRequest.surname(),
                    registerRequest.countryCode(),
                    registerRequest.phoneNumber()
            );
            newUser.setRole(Role.ROLE_CUSTOMER);
            userRepository.save(newUser);
        }catch (DuplicateKeyException ex){
            throw new UserAlreadyExistsException("User with this email or phone number already exists");
        }
    }


    @Transactional
    public String login(LoginRequest loginRequest) {
        UserDetails userDetails;
        try {
            userDetails = seatlockUserDetailsService.loadUserByUsername(loginRequest.email());
        } catch (UsernameNotFoundException ex) {
            throw new InvalidCredentialsException("Invalid credentials");
        }
        if(!passwordEncoder.matches(loginRequest.password(), userDetails.getPassword())){
            throw new InvalidCredentialsException("Invalid credentials");
        }
        String token = jwtUtils.generateToken(userDetails);
        if (userDetails instanceof cz.fit.cvut.seatlock.security.SeatlockUserDetails details)
            userRepository.recordSuccessfulLogin(details.getId());
        return token;
    }
}
