package com.example.server.config;

import com.example.server.common.ErrorCode;
import com.example.server.common.Result;
import com.example.server.service.AuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class AuthInterceptor implements HandlerInterceptor {

  private final AuthService authService;
  private final ObjectMapper objectMapper;

  public AuthInterceptor(AuthService authService, ObjectMapper objectMapper) {
    this.authService = authService;
    this.objectMapper = objectMapper;
  }

  @Override
  public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
      throws Exception {
    if ("OPTIONS".equalsIgnoreCase(request.getMethod())) return true;
    try {
      Long userId = authService.resolveUser(request.getHeader("Authorization"));
      request.setAttribute(AuthService.REQUEST_USER_ID, userId);
      return true;
    } catch (SecurityException e) {
      // The interceptor returns before DispatcherServlet and bypasses @RestControllerAdvice.
      // It must write the unified response itself; otherwise 401 would be a plain-text error,
      // breaking the {code,message,data} error contract and requiring special frontend handling.
      response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
      response.setCharacterEncoding(StandardCharsets.UTF_8.name());
      response.setContentType(MediaType.APPLICATION_JSON_VALUE);
      objectMapper.writeValue(
          response.getWriter(), Result.error(ErrorCode.UNAUTHORIZED, e.getMessage()));
      return false;
    }
  }
}
