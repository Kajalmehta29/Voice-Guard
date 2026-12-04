package com.voiceguard.security;

import com.voiceguard.common.Sha256Util;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String API_KEY_HEADER = "X-API-Key";
    private final IngestionClientRepository clientRepository;

    public ApiKeyAuthenticationFilter(IngestionClientRepository clientRepository) {
        this.clientRepository = clientRepository;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            String rawKey = request.getHeader(API_KEY_HEADER);
            if (rawKey != null && !rawKey.isBlank()) {
                String keyHash = Sha256Util.sha256Hex(rawKey.trim());
                clientRepository.findByApiKeyHashAndActiveTrue(keyHash).ifPresent(client -> {
                    IngestionClientPrincipal principal = new IngestionClientPrincipal(
                            client.getId(),
                            client.getClientKeyId(),
                            client.getTenantId(),
                            client.getSourceSystem(),
                            client.getName()
                    );
                    var auth = new UsernamePasswordAuthenticationToken(
                            principal,
                            null,
                            List.of(new SimpleGrantedAuthority(UserRole.INGESTION_CLIENT.asAuthority()))
                    );
                    SecurityContextHolder.getContext().setAuthentication(auth);
                });
            }
        }
        filterChain.doFilter(request, response);
    }
}
