package ma.amcc;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app")
public record AppProps(String baseUrl, String adminEmail, boolean adminTotp, String mailMode, String mailFrom, Ai ai) {
    public record Ai(String baseUrl, String model, String apiKey, Duration timeout, String reasoningEffort) {}
}
