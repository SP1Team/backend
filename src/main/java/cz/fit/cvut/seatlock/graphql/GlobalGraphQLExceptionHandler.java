package cz.fit.cvut.seatlock.graphql;

import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.schema.DataFetchingEnvironment;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.graphql.data.method.annotation.GraphQlExceptionHandler;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.BindException;
import org.springframework.validation.method.MethodValidationException;
import org.springframework.web.bind.annotation.ControllerAdvice;

import java.util.Objects;

@Slf4j
@ControllerAdvice
public class GlobalGraphQLExceptionHandler {

    @GraphQlExceptionHandler
    public GraphQLError handleEventPricingException(cz.fit.cvut.seatlock.exception.EventPricingException ex, DataFetchingEnvironment env) {
        return GraphqlErrorBuilder.newError().errorType(ErrorType.BAD_REQUEST).message(ex.getMessage())
                .extensions(java.util.Map.of("code", ex.getCode()))
                .path(env.getExecutionStepInfo().getPath()).location(env.getField().getSourceLocation()).build();
    }

    @GraphQlExceptionHandler
    public GraphQLError handleRestrictionSyncPendingException(cz.fit.cvut.seatlock.exception.RestrictionSyncPendingException ex, DataFetchingEnvironment env) {
        return GraphqlErrorBuilder.newError().errorType(ErrorType.INTERNAL_ERROR).message(ex.getMessage())
                .extensions(java.util.Map.of("code", "RESTRICTION_CHECK_UNAVAILABLE"))
                .path(env.getExecutionStepInfo().getPath()).location(env.getField().getSourceLocation()).build();
    }

    @GraphQlExceptionHandler
    public GraphQLError handleAccountBannedException(cz.fit.cvut.seatlock.exception.AccountBannedException ex, DataFetchingEnvironment env) {
        return GraphqlErrorBuilder.newError().errorType(ErrorType.FORBIDDEN).message("Account is banned")
                .extensions(java.util.Map.of("code", "ACCOUNT_BANNED"))
                .path(env.getExecutionStepInfo().getPath()).location(env.getField().getSourceLocation()).build();
    }

    @GraphQlExceptionHandler
    public GraphQLError handleAccessDeniedException(AccessDeniedException ex, DataFetchingEnvironment env) {

        log.warn("Access denied for path: {}", env.getExecutionStepInfo().getPath());

        return GraphqlErrorBuilder.newError()
                .errorType(ErrorType.FORBIDDEN)
                .message("You do not have permission to execute this action.")
                .path(env.getExecutionStepInfo().getPath())
                .location(env.getField().getSourceLocation())
                .build();
    }

    @GraphQlExceptionHandler
    public GraphQLError handleIllegalArgumentException(IllegalArgumentException ex, DataFetchingEnvironment env) {

        return GraphqlErrorBuilder.newError()
                .errorType(ErrorType.BAD_REQUEST)
                .message(ex.getMessage())
                .path(env.getExecutionStepInfo().getPath())
                .location(env.getField().getSourceLocation())
                .build();
    }

    @GraphQlExceptionHandler
    public GraphQLError handleConstraintViolationException(ConstraintViolationException ex, DataFetchingEnvironment env) {

        String message = ex.getConstraintViolations().stream()
                .map(violation -> violation.getMessage())
                .distinct()
                .sorted()
                .reduce((first, second) -> first + "; " + second)
                .orElse("Invalid request parameters");

        return GraphqlErrorBuilder.newError()
                .errorType(ErrorType.BAD_REQUEST)
                .message(message)
                .path(env.getExecutionStepInfo().getPath())
                .location(env.getField().getSourceLocation())
                .build();
    }

    @GraphQlExceptionHandler
    public GraphQLError handleBindException(BindException ex, DataFetchingEnvironment env) {

        String message = ex.getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .distinct()
                .sorted()
                .reduce((first, second) -> first + "; " + second)
                .orElse("Validation failed");

        return GraphqlErrorBuilder.newError()
                .errorType(ErrorType.BAD_REQUEST)
                .message(message)
                .path(env.getExecutionStepInfo().getPath())
                .location(env.getField().getSourceLocation())
                .build();
    }

    @GraphQlExceptionHandler
    public GraphQLError handleMethodValidationException(MethodValidationException ex, DataFetchingEnvironment env) {

        String message = ex.getAllErrors().stream()
                .map(err -> err.getDefaultMessage())
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .reduce((first, second) -> first + "; " + second)
                .orElse("Validation failed");

        return GraphqlErrorBuilder.newError()
                .errorType(ErrorType.BAD_REQUEST)
                .message(message)
                .path(env.getExecutionStepInfo().getPath())
                .location(env.getField().getSourceLocation())
                .build();
    }

    @GraphQlExceptionHandler
    public GraphQLError handleGenericException(Exception ex, DataFetchingEnvironment env) {

        log.error("Unhandled exception while executing GraphQL query/mutation at path: {}",
                env.getExecutionStepInfo().getPath(), ex);

        return GraphqlErrorBuilder.newError()
                .errorType(ErrorType.INTERNAL_ERROR)
                .message("Internal server error. Please try again later.")
                .path(env.getExecutionStepInfo().getPath())
                .location(env.getField().getSourceLocation())
                .build();
    }
}
