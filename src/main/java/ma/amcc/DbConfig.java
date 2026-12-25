package ma.amcc;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/** SQLite has no date type: this reads its UTC text dates. */
@Configuration
class DbConfig {
    @Bean
    JdbcClient jdbcClient(NamedParameterJdbcTemplate template) {
        var conversion = new DefaultConversionService();
        conversion.addConverter(String.class, OffsetDateTime.class,
                s -> LocalDateTime.parse(s.replace(' ', 'T')).atOffset(ZoneOffset.UTC));
        return JdbcClient.create(template, conversion);
    }
}
