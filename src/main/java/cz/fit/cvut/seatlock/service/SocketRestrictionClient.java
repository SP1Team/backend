package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.UserRestriction;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;

@Component
public class SocketRestrictionClient {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    @Value("${SOCKET_INTERNAL_URL:http://localhost:8081}") private String baseUrl;
    @Value("${SEATLOCK_INTERNAL_TOKEN:}") private String token;

    public void deliver(UserRestriction restriction) throws Exception {
        if (token.isBlank()) throw new IllegalStateException("SEATLOCK_INTERNAL_TOKEN is required");
        String body = "{\"banned\":" + restriction.banned() + ",\"version\":" + restriction.restrictionVersion()
                + ",\"lastBanVersion\":" + restriction.lastBanVersion() + "}";
        var request = HttpRequest.newBuilder(URI.create(baseUrl + "/internal/users/" + restriction.id() + "/restriction"))
                .timeout(Duration.ofSeconds(3)).header("Content-Type", "application/json")
                .header("X-Seatlock-Internal-Token", token).PUT(HttpRequest.BodyPublishers.ofString(body)).build();
        if (client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() != 200)
            throw new IllegalStateException("Socket restriction synchronization failed");
    }
}
