package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.UserAccount;
import com.datapulse.ai.core.domain.UserStatus;
import com.datapulse.ai.core.ports.UserRepositoryPort;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;
    private final UserRepositoryPort userRepository;

    public JwtAuthenticationFilter(JwtService jwtService, UserRepositoryPort userRepository) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            chain.doFilter(request, response);
            return;
        }

        Optional<JwtClaims> claims = jwtService.verify(header.substring(BEARER_PREFIX.length()).trim());
        if (claims.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }

        Optional<UserAccount> user = userRepository.findById(claims.get().userId());
        if (user.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }

        if (user.get().status() == UserStatus.SUSPENDED) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN, "Account is suspended");
            return;
        }

        AuthPrincipal principal = new AuthPrincipal(
                user.get().id(), user.get().role(), user.get().organizationId(),
                user.get().email(), user.get().phone());
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_" + user.get().role().name())));
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);

        chain.doFilter(request, response);
    }

    private static void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write(String.format(
                "{\"status\":%d,\"error\":\"%s\",\"message\":\"%s\"}",
                status, status == 403 ? "Forbidden" : "Unauthorized", message));
    }
}
