package cz.fit.cvut.seatlock.graphql;

import cz.fit.cvut.seatlock.config.GraphQlConfig;
import cz.fit.cvut.seatlock.domain.User;
import cz.fit.cvut.seatlock.domain.enums.*;
import cz.fit.cvut.seatlock.repository.*;
import cz.fit.cvut.seatlock.security.*;
import cz.fit.cvut.seatlock.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.GraphQlTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@GraphQlTest({ActivityResolver.class,PerformerResolver.class})
@Import({GraphQlConfig.class,GlobalGraphQLExceptionHandler.class,AccountRestrictions.class})
class BannedOrganizerGraphQlTest {
    @Autowired GraphQlTester tester;
    @MockitoBean UserRepository users;
    @MockitoBean ActivityService activities;
    @MockitoBean PerformerService performers;
    @MockitoBean HallRepository halls;
    @MockitoBean ActivityCategoryRepository categories;
    @MockitoBean PerformerRepository performerRepository;
    UUID organizer=UUID.randomUUID();
    User user;
    @BeforeEach void signedIn(){
        user=new User();user.setId(organizer);user.setRole(Role.ROLE_ORGANIZATION);
        when(users.findById(organizer)).thenReturn(Optional.of(user));
        // An older socket/request principal is intentionally still marked active.
        var principal=new SeatlockUserDetails(organizer,"organizer@example.invalid","unused",List.of(Role.ROLE_ORGANIZATION));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,principal.getAuthorities()));
    }
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @Test void bannedOrganizerCannotDeletePublishedEntities(){
        user.setAccountStatus(AccountStatus.BANNED);
        for(String action:List.of("deleteActivity","deletePerformer")){
            tester.document("mutation($id:ID!){"+action+"(id:$id)}").variable("id",UUID.randomUUID().toString()).execute()
                    .errors().satisfy(errors->assertThat(errors).hasSize(1).allSatisfy(error->{
                        assertThat(error.getErrorType()).isEqualTo(ErrorType.FORBIDDEN);
                        assertThat(error.getExtensions()).containsEntry("code","ACCOUNT_BANNED");
                        assertThat(error.getMessage()).isEqualTo("Account is banned");
                    }));
        }
        verifyNoInteractions(activities,performers);
    }
    @Test void activeOrganizerRetainsManagementAccess(){
        UUID activity=UUID.randomUUID();when(activities.deleteActivity(activity)).thenReturn(true);
        tester.document("mutation($id:ID!){deleteActivity(id:$id)}").variable("id",activity.toString()).execute()
                .errors().verify().path("deleteActivity").entity(Boolean.class).isEqualTo(true);
    }
}
