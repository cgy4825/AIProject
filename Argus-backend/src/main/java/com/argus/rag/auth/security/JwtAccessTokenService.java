package com.argus.rag.auth.security;

import com.argus.rag.auth.config.AuthProperties;
import com.argus.rag.common.enums.SystemRole;
import com.argus.rag.common.exception.BusinessException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

/**
 * JWT Access Token 签发与解析服务。
 * <p>
 * 使用 HMAC-SHA 签名，密钥从配置读取，最短要求 32 字节。
 */
@Service
public class JwtAccessTokenService {

    private static final String USER_ID_CLAIM = "uid";
    private static final String DISPLAY_NAME_CLAIM = "displayName";
    private static final String SYSTEM_ROLE_CLAIM = "systemRole";
    private static final String MUST_CHANGE_PASSWORD_CLAIM = "mustChangePassword";
    private static final int MIN_SECRET_LENGTH = 32;

    //配置属性（密钥、过期时间、签发者等）
    private final AuthProperties authProperties;
    // 时间源（可测试注入）
    private final Clock clock;
    // HMAC 签名密钥（构造时一次性生成）
    private final SecretKey signingKey;

    public JwtAccessTokenService(AuthProperties authProperties, Clock clock) {
        this.authProperties = authProperties;
        this.clock = clock;
        this.signingKey = buildSigningKey(authProperties.getJwtSecret());
    }

    /** 签发 access token */
   /*
   想象你去酒店入住：
    前台验证你的身份证（登录：用户名+密码）
    给你一张房卡（就是 JWT token）
    之后你刷房卡开门、用电梯、去健身房——不需要每次都出示身份证
    房卡里有你的信息（房间号、姓名、入住天数），也有过期时间
    issueToken 就是制作这张房卡的过程
    */
    public String issueToken(TokenSubject subject) {
        Instant issuedAt = clock.instant();
        /*
        为什么不用 new Date() 或 LocalDateTime.now()？
        因为 clock 是注入的，测试时可以替换成一个固定时间，
        这样就能精确验证"token 是否过期"的逻辑。这是可测试性设计。
         */
        // 计算 token 过期时间：从配置文件读取过期分钟数（默认 30 分钟），加上当前时间
        Instant expiresAt = issuedAt.plus(authProperties.getAccessTokenExpireMinutes(), ChronoUnit.MINUTES);
        return Jwts.builder()
                .issuer(authProperties.getIssuer())
                .subject(subject.userCode())
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiresAt))
                .claim(USER_ID_CLAIM, subject.userId())
                .claim(DISPLAY_NAME_CLAIM, subject.displayName())
                .claim(SYSTEM_ROLE_CLAIM, subject.systemRole().name())
                .claim(MUST_CHANGE_PASSWORD_CLAIM, subject.mustChangePassword())
                .signWith(signingKey)
                .compact();
        /*
        ① .issuer(authProperties.getIssuer())
        签发者是谁。默认值是 "argus-rag"。
        就像房卡上印着"XX酒店签发"，用来防止其他系统的 token 混进来。
        ② .subject(subject.userCode())
        token 的主体，这里用用户账号（如 "admin"）。
        这是 JWT 标准字段 sub，表示"这张卡是给谁开的"。
        ③ .issuedAt(Date.from(issuedAt))
        签发时间。记录"什么时候发的"。
        注意 Date.from() 是因为 JJWT 库比较老，只接受 java.util.Date，而代码内部用的是更现代的 Instant，所以需要转换。
        ④ .expiration(Date.from(expiresAt))
        过期时间。超过这个时间，token 就失效了。
        ⑤ .claim(key, value) × 4 — 自定义字段
        JWT 标准字段不够用，可以加自定义字段（就像在房卡上额外写入你的 VIP 等级、偏好等）：
        这样 token 被解析后，后端就能直接从中读取这些信息，不需要再查数据库。
        ⑥ .signWith(signingKey)
        签名。用 HMAC-SHA 算法 + 密钥，对前面所有内容计算一个签名。
        签名的作用：防篡改。如果有人偷偷改了 token 里的 uid 从 1 改成 999，
        签名校验会失败，服务器会拒绝这个 token。
        ⑦ .compact()
        打包成字符串。把前面构建好的头部 + 载荷 + 签名，
        编码成一个紧凑的字符串，就是最终返回给前端的 token。
         */
    }

    /** 解析并校验 access token */
    public AccessTokenClaims parse(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload(); // 取出载荷（JSON 部分）
            //解析成功后，claims 就是一个 Map 结构，包含了 token 里所有的字段

            // 校验 claims 的完整性和有效性
            validateClaims(claims);
            return new AccessTokenClaims(
                    claims.get(USER_ID_CLAIM, Long.class),
                    claims.getSubject(),
                    claims.get(DISPLAY_NAME_CLAIM, String.class),
                    SystemRole.valueOf(claims.get(SYSTEM_ROLE_CLAIM, String.class)),
                    claims.get(MUST_CHANGE_PASSWORD_CLAIM, Boolean.class),
                    claims.getIssuedAt().toInstant(),
                    claims.getExpiration().toInstant()
            );
        } catch (BusinessException exception) {
            throw exception;
        } catch (JwtException | IllegalArgumentException exception) {
            throw new BusinessException("access token 非法或已过期", exception);
        } catch (RuntimeException exception) {
            throw new BusinessException("access token 非法或已过期", exception);
        }
    }

    /** 校验 claims 完整性 */
    private void validateClaims(Claims claims) {
        // 检查1：签发者必须匹配（防止其他系统的 token 混入）
        if (!authProperties.getIssuer().equals(claims.getIssuer())) {
            throw new BusinessException("access token 非法或已过期");
        }
        // 检查2：所有必填字段都不能为 null
        if (claims.getSubject() == null
                || claims.get(USER_ID_CLAIM, Long.class) == null
                || claims.get(DISPLAY_NAME_CLAIM, String.class) == null
                || claims.get(SYSTEM_ROLE_CLAIM, String.class) == null
                || claims.get(MUST_CHANGE_PASSWORD_CLAIM, Boolean.class) == null
                || claims.getIssuedAt() == null
                || claims.getExpiration() == null) {
            throw new BusinessException("access token 非法或已过期");
        }
    }

    /** 从配置的字符串构建 HMAC 密钥 */
    private SecretKey buildSigningKey(String jwtSecret) {
        byte[] secretBytes = jwtSecret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < MIN_SECRET_LENGTH) {
            throw new IllegalStateException("JWT secret 至少需要 32 字节");
        }
        return Keys.hmacShaKeyFor(secretBytes);
    }

    /** 签发 token 时的主题信息 */
    public record TokenSubject(
            Long userId,
            String userCode,
            String displayName,
            SystemRole systemRole,
            boolean mustChangePassword
    ) {
    }

    /** 解析 token 后的声明信息 */
    public record AccessTokenClaims(
            Long userId,
            String userCode,
            String displayName,
            SystemRole systemRole,
            boolean mustChangePassword,
            Instant issuedAt,
            Instant expiresAt
    ) {
    }
}
