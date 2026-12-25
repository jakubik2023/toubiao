package com.aitoubiao.config;

import com.aitoubiao.service.SecurityService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AuthFilter extends OncePerRequestFilter {
    private final SecurityService security;
    public AuthFilter(SecurityService security) { this.security = security; }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = security.tokenFromRequest(request);
        if (token == null) {
            request.setAttribute("authError", "请先登录");
        } else {
            Map<String, Object> user = security.findUserByToken(token);
            if (user == null) request.setAttribute("authError", "登录已过期，请重新登录");
            else request.setAttribute("currentUser", user);
        }
        chain.doFilter(request, response);
    }
}
