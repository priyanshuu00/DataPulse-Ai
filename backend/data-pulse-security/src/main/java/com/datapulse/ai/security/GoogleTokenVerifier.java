package com.datapulse.ai.security;

import com.datapulse.ai.shared.exception.ServiceUnavailableException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Verifies Google ID tokens through Google's tokeninfo endpoint. */
@Component
public class GoogleTokenVerifier {

    private static final String TOKENINFO_URL = "https://oauth2.googleapis.com/tokeninfo?id_token=";

    private final String clientId;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    public GoogleTokenVerifier(@Value("${GOOGLE_CLIENT_ID:}") String clientId) {
        this.clientId = clientId == null ? "" : clientId.trim();
    }

    public GoogleUser verify(String idToken) {
        if (clientId.isEmpty()) {
            throw new ServiceUnavailableException("Google sign-in is not configured on this server");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(TOKENINFO_URL + URLEncoder.encode(idToken, StandardCharsets.UTF_8)))
                    .timeout(Duration.ofSeconds(8))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalArgumentException("Invalid Google ID token");
            }

            JsonNode body = mapper.readTree(response.body());
            if (!clientId.equals(body.path("aud").asText())) {
                throw new IllegalArgumentException("Google token was issued for a different client");
            }
            boolean verified = body.path("email_verified").asBoolean(false)
                    || "true".equals(body.path("email_verified").asText());
            if (!verified) {
                throw new IllegalArgumentException("Google email is not verified");
            }
            String email = body.path("email").asText(null);
            if (email == null || email.isBlank()) {
                throw new IllegalArgumentException("Google token did not include an email");
            }
            String name = body.path("name").asText(email);
            return new GoogleUser(body.path("sub").asText(), email, name);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ServiceUnavailableException("Google token verification is temporarily unavailable");
        }
    }

    public record GoogleUser(String subject, String email, String name) {}
}
