package com.credx.dispatchhub.config;

import com.credx.dispatchhub.security.CustomUserDetailsService;
import com.credx.dispatchhub.security.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final CustomUserDetailsService userDetailsService;
    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    @org.springframework.beans.factory.annotation.Value("${dispatchhub.cors.allowed-origins}")
    private String allowedOrigins;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public DaoAuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider();
        provider.setUserDetailsService(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return provider;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/auth/**").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        // SSE streams carry no Authorization header - EventSource
                        // cannot set one. They are authorized instead by a
                        // single-use, short-lived, topic-bound ticket that was
                        // minted by an ordinary authenticated request which DID
                        // run the ownership check (see TripController
                        // #tripStreamTicket). StreamTicketService.consume throws
                        // AccessDeniedException before any emitter is created, so
                        // permitAll here opens no unauthenticated data path.
                        // Must precede the /api/trips/** rule below to win.
                        .requestMatchers(HttpMethod.GET, "/api/trips/stream", "/api/trips/*/stream").permitAll()
                        .requestMatchers("/api/drivers/**").hasAnyRole("ADMIN", "DRIVER")
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        // Trip endpoints are intentionally left open to any authenticated
                        // user at the security-filter level; per-endpoint role gates
                        // (@PreAuthorize) plus fine-grained ownership checks (rider owns
                        // this trip / driver assigned to this trip / ADMIN) are enforced
                        // in TripController/TripService - see TripService.assertTripParty.
                        .requestMatchers("/api/trips/**").authenticated()
                        .requestMatchers("/api/riders/**").authenticated()
                        .anyRequest().authenticated())
                .authenticationProvider(authenticationProvider())
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of(allowedOrigins.split(",")));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        // Response headers are NOT readable cross-origin unless explicitly
        // exposed. Without this the browser silently hides Retry-After and the
        // 429 message loses its countdown.
        configuration.setExposedHeaders(List.of("Retry-After"));
        // NOTE: allowCredentials(true) is incompatible with an allowed-origin
        // of "*" - Spring Security throws at request time. Always configure
        // CORS_ALLOWED_ORIGINS as an explicit comma-separated list.
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
