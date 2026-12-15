package cz.fit.cvut.seatlock.security;

import io.grpc.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
public class InternalGrpcAuthentication implements ServerInterceptor {
    private static final Metadata.Key<String> TOKEN = Metadata.Key.of("x-seatlock-internal-token", Metadata.ASCII_STRING_MARSHALLER);
    @Value("${SEATLOCK_INTERNAL_TOKEN:}") private String token;
    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
                                                               ServerCallHandler<ReqT, RespT> next) {
        String supplied = headers.get(TOKEN);
        if (token.isBlank() || supplied == null || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
            call.close(Status.UNAUTHENTICATED, new Metadata());
            return new ServerCall.Listener<>() {};
        }
        return next.startCall(call, headers);
    }
}
