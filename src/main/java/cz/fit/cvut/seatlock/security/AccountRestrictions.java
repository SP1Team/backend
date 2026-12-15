package cz.fit.cvut.seatlock.security;

import cz.fit.cvut.seatlock.domain.enums.AccountStatus;
import cz.fit.cvut.seatlock.exception.AccountBannedException;
import cz.fit.cvut.seatlock.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component("accountRestrictions")
@RequiredArgsConstructor
public class AccountRestrictions {
    private final UserRepository repository;
    public void requireManagement() {
        if (!allowManagement(org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()))
            throw new org.springframework.security.access.AccessDeniedException("User not authenticated");
    }
    public boolean allowManagement(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof SeatlockUserDetails details)) return false;
        var user = repository.findById(details.getId()).orElse(null);
        if (user == null) return false;
        if (user.getAccountStatus() == AccountStatus.BANNED) throw new AccountBannedException();
        return true;
    }
}
