package com.argus.rag.auth.security;

import com.argus.rag.common.api.ApiResponse;
import com.argus.rag.common.exception.BusinessException;
import com.argus.rag.common.security.AuthenticatedUser;
import com.argus.rag.common.security.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * JWT 认证过滤器。
 * <p>
 * 从 Authorization 头提取 Bearer token，解析后设置 request attribute 供后续控制器使用。
 * 对 /api/auth/* 路径跳过过滤。
 */
@Slf4j
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";
    /** 无需认证的路径 */
    private static final String LOGIN_PATH = "/api/auth/login";
    private static final String REGISTER_PATH = "/api/auth/register";
    private static final String REFRESH_PATH = "/api/auth/refresh";
    private static final String LOGOUT_PATH = "/api/auth/logout";

    private final JwtAccessTokenService jwtAccessTokenService;
    private final ObjectMapper objectMapper;

    public JwtAuthenticationFilter(
            JwtAccessTokenService jwtAccessTokenService,
            ObjectMapper objectMapper
    ) {
        this.jwtAccessTokenService = jwtAccessTokenService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        // 获取 Authorization 头
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null) {
            log.debug("请求无 Authorization header: path={}", request.getRequestURI());
            filterChain.doFilter(request, response);
            /*
            没有 token 不代表报错，而是直接放行。
            因为有些路径本身就不需要认证（比如静态资源），
            是否真正需要认证由 Controller 层决定
             */
            return;
        }
        // 提取 token
        String accessToken;
        //兼容两种写法：Bearer xxx 和直接传 token
        if (authorization.startsWith(BEARER_PREFIX)) {
            accessToken = authorization.substring(BEARER_PREFIX.length()).trim();
        } else {
            accessToken = authorization.trim();
        }
        // 验证 token
        if (accessToken.isEmpty()) {
            writeUnauthorized(response, "access token 非法或已过期");//返回 401
            return;
        }
        try {
            JwtAccessTokenService.AccessTokenClaims claims = jwtAccessTokenService.parse(accessToken);
            log.debug("JWT 认证成功: userId={}, path={}", claims.userId(), request.getRequestURI());
            UserContext.set(new AuthenticatedUser(
                    claims.userId(),
                    claims.userCode(),
                    claims.displayName(),
                    claims.systemRole(),
                    claims.mustChangePassword()
            ));//存入用户信息到ThreadLocal
            filterChain.doFilter(request, response);
        } catch (BusinessException exception) {
            log.debug("JWT 认证失败: {} path={}", exception.getMessage(), request.getRequestURI());
            writeUnauthorized(response, exception.getMessage());
        } finally {
            /*
            Tomcat 用线程池处理请求，一个线程会被复用处理多个请求。
            finally 中 clear() 是必须的，否则下一个请求复用这个线程时，
            会拿到上一个请求的用户信息，造成身份串号。
             */
            UserContext.clear();
        }
    }

    /** 认证白名单路径跳过过滤 */
    /**
     * getRequestURI() 返回的就是不含 query string 的路径，所以 equals 精确匹配完全够用
     * equals = 精确匹配，只放行已知安全的路径
     * startsWith = 前缀匹配，可能意外放行不该放行的路径
     * @param request
     * @return
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String requestUri = request.getRequestURI();
        return LOGIN_PATH.equals(requestUri)
                || REGISTER_PATH.equals(requestUri)
                || REFRESH_PATH.equals(requestUri)
                || LOGOUT_PATH.equals(requestUri);
    }

    private void writeUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), new ApiResponse<>(false, null, message));
    }

}
