package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.UpdateUserRequest;
import cz.fit.cvut.seatlock.dto.UserResponse;
import cz.fit.cvut.seatlock.repository.OrderRepository;
import cz.fit.cvut.seatlock.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class UserService {
    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final PasswordEncoder passwordEncoder;

    public UserResponse me(java.util.UUID id) {
        return userRepository.findById(id).map(this::response).orElse(null);
    }

    public UserResponse me(String email) {
        var user = userRepository.findUserByEmail(email).orElseThrow(() -> new RuntimeException("User not found"));
        return response(user);
    }

    private UserResponse response(cz.fit.cvut.seatlock.domain.User user) {
        String phone = "+" + user.getCountryCode().replace("+", "") + user.getPhoneNumber();
        return new UserResponse(user.getId(), user.getName(), user.getSurname(), user.getEmail(), user.getRole().getAuthority(), phone, user.getAccountStatus().name());
    }

    @Transactional
    public Boolean updateUser(java.util.UUID id, UpdateUserRequest input) {
        var user = userRepository.findById(id).orElseThrow(() -> new org.springframework.security.access.AccessDeniedException("User not found"));

        if (input.name() != null) {
            user.setName(input.name());
        }
        if (input.surname() != null) {
            user.setSurname(input.surname());
        }
        if (input.email() != null) {
            user.setEmail(input.email());
        }
        if (input.password() != null) {
            user.setPassword(passwordEncoder.encode(input.password()));
        }

        userRepository.save(user);
        return true;
    }
}
