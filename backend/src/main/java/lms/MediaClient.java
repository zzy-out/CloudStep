package lms;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import static lms.Application.env;

@Component
class MediaClient {
    final RestClient client;

    MediaClient() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        String secret = env("LMS_MEDIA_SECRET");
        if (secret.length() < 32) throw new IllegalArgumentException("LMS_MEDIA_SECRET too short");
        client = RestClient.builder().requestFactory(factory)
                .baseUrl("http://127.0.0.1:" + System.getenv().getOrDefault("MEDIA_PORT", "4090"))
                .defaultHeader("Authorization", "Bearer " + secret).build();
    }

    void disconnect(Accounts.Session session) {
        if (session==null) return;
        try {
            client.post().uri("/disconnect").body(Map.of("session",session.connection())).retrieve().toBodilessEntity();
        } catch (RestClientException ex) {
            System.getLogger("media").log(System.Logger.Level.WARNING,"Media disconnected, relying on lease expiry");
        }
    }
}
