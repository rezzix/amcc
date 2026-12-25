package ma.amcc;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class SecurityConfig {
    static final String UID = "uid", VERSION = "ver";

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    /** Login is handled by AuthController; this only disables Boot's generated default user. */
    @Bean
    AuthenticationManager authenticationManager() {
        return a -> { throw new UnsupportedOperationException(); };
    }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, JdbcClient db) throws Exception {
        return http
                .csrf(c -> c.spa())
                .securityContext(c -> c.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .requestCache(c -> c.disable())
                .formLogin(c -> c.disable())
                .httpBasic(c -> c.disable())
                .logout(c -> c.disable())
                .headers(h -> h
                        // Written up front: otherwise pages forwarded to index.html are sent without them.
                        .withObjectPostProcessor(new ObjectPostProcessor<HeaderWriterFilter>() {
                            @Override
                            public <O extends HeaderWriterFilter> O postProcess(O filter) {
                                filter.setShouldWriteHeadersEagerly(true);
                                return filter;
                            }
                        })
                        .contentSecurityPolicy(c -> c.policyDirectives("default-src 'self'; img-src 'self' data: blob:; "
                                + "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"))
                        .referrerPolicy(r -> r.policy(org.springframework.security.web.header.writers
                                .ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)))
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/auth/**").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().permitAll()) // static front-end files
                .addFilterBefore(new SessionUserFilter(db), AuthorizationFilter.class)
                .build();
    }

    /** Reloads the user on every request, so disabling an account or resetting a password ends its sessions. */
    static class SessionUserFilter extends OncePerRequestFilter {
        private final JdbcClient db;

        SessionUserFilter(JdbcClient db) {
            this.db = db;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            var session = req.getSession(false);
            if (session != null && session.getAttribute(UID) instanceof UUID uid && req.getRequestURI().startsWith("/api/")) {
                db.sql("select id, email, display_name, role from users where id=? and status='ACTIVE' and session_version=?")
                        .params(uid, session.getAttribute(VERSION)).query(User.class).optional()
                        .ifPresentOrElse(u -> {
                            var context = SecurityContextHolder.createEmptyContext();
                            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                                    u, null, List.of(new SimpleGrantedAuthority("ROLE_" + u.role()))));
                            SecurityContextHolder.setContext(context);
                        }, session::invalidate);
            }
            chain.doFilter(req, res);
        }
    }
}
