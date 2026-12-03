package com.sableos.web.security;

import com.sableos.core.security.AuthenticationResolver;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import com.sableos.core.security.UnauthenticatedException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Bearer、HMAC 网关头和可选 mTLS。不读取请求体 userId，也不按来源地址放行。 */
public final class WebAuthenticationResolver implements AuthenticationResolver {

  static final String AUTHORIZATION = "Authorization";
  static final String BEARER_PREFIX = "Bearer ";
  private static final int BEARER_PREFIX_LENGTH = BEARER_PREFIX.length();
  private static final String ADMIN_ROLE = "ADMIN";
  static final String PRINCIPAL = "X-Sableos-Principal";
  static final String ROLES = "X-Sableos-Roles";
  static final String TIMESTAMP = "X-Sableos-Timestamp";
  static final String SIGNATURE = "X-Sableos-Signature";
  static final String CERTIFICATES = "jakarta.servlet.request.X509Certificate";

  private final SecurityProperties properties;

  public WebAuthenticationResolver(SecurityProperties properties) {
    this.properties = properties;
  }

  @Override
  public Principal resolve(CredentialSource source) {
    String authorization = source.header(AUTHORIZATION);
    if (authorization != null
        && authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX_LENGTH)) {
      String token = authorization.substring(BEARER_PREFIX_LENGTH).trim();
      if (token.isEmpty()) {
        throw new UnauthenticatedException("Authentication required");
      }
      Principal matched = matchBearer(token);
      if (matched == null) {
        throw new UnauthenticatedException("Authentication required");
      }
      return matched;
    }
    String signature = source.header(SIGNATURE);
    if (signature != null && !signature.isBlank()) {
      return verifyGateway(source, signature.trim());
    }
    if (properties.mtls().enabled()) {
      Principal fromCertificate = fromCertificate(source.attribute(CERTIFICATES));
      if (fromCertificate != null) {
        return fromCertificate;
      }
    }
    return Principal.ANONYMOUS;
  }

  private Principal matchBearer(String presented) {
    for (SecurityProperties.Token token : properties.tokens()) {
      if (token.token() == null || token.id() == null || token.id().isBlank()) {
        continue;
      }
      if (constantTime(presented, token.token())) {
        return new Principal(
            token.id(),
            typeOf(token.type(), token.roles()),
            setOf(token.roles()),
            setOf(token.allowedAgents()));
      }
    }
    return null;
  }

  private Principal verifyGateway(CredentialSource source, String signature) {
    String secret = properties.gateway().sharedSecret();
    if (secret == null || secret.isBlank()) {
      throw new UnauthenticatedException("Authentication required");
    }
    String principal = source.header(PRINCIPAL);
    String roles = source.header(ROLES);
    String timestamp = source.header(TIMESTAMP);
    if (principal == null || principal.isBlank() || timestamp == null || timestamp.isBlank()) {
      throw new UnauthenticatedException("Authentication required");
    }
    long epochSeconds = parseEpoch(timestamp.trim());
    long skew = Math.max(properties.gateway().maxSkewSeconds(), 0);
    long now = Instant.now().getEpochSecond();
    if (Math.abs(now - epochSeconds) > skew) {
      throw new UnauthenticatedException("Authentication required");
    }
    String canonical =
        principal.trim() + "\n" + (roles == null ? "" : roles.trim()) + "\n" + timestamp.trim();
    String expected = hmacHex(secret, canonical);
    if (!constantTime(signature, expected)) {
      throw new UnauthenticatedException("Authentication required");
    }
    Set<String> roleSet = splitRoles(roles);
    return new Principal(principal.trim(), typeOf(null, roleSet), roleSet, Set.of());
  }

  private static Principal fromCertificate(Object attribute) {
    if (!(attribute instanceof X509Certificate[] certificates) || certificates.length == 0) {
      return null;
    }
    String subject = certificates[0].getSubjectX500Principal().getName();
    if (subject.isBlank()) {
      return null;
    }
    return new Principal(subject, PrincipalType.USER, Set.of(), Set.of());
  }

  private static long parseEpoch(String timestamp) {
    try {
      return Long.parseLong(timestamp);
    } catch (NumberFormatException ex) {
      throw new UnauthenticatedException("Authentication required");
    }
  }

  private static String hmacHex(String secret, String canonical) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      byte[] raw = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
      StringBuilder builder = new StringBuilder(raw.length * 2);
      for (byte value : raw) {
        builder.append(Character.forDigit((value >> 4) & 0xF, 16));
        builder.append(Character.forDigit(value & 0xF, 16));
      }
      return builder.toString();
    } catch (GeneralSecurityException ex) {
      throw new UnauthenticatedException("Authentication required");
    }
  }

  private static boolean constantTime(String left, String right) {
    byte[] a = sha256(left);
    byte[] b = sha256(right);
    return MessageDigest.isEqual(a, b);
  }

  private static byte[] sha256(String value) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException ex) {
      return new byte[32];
    }
  }

  private static PrincipalType typeOf(String type, java.util.Collection<String> roles) {
    if (type != null && !type.isBlank()) {
      try {
        return PrincipalType.valueOf(type.trim().toUpperCase(java.util.Locale.ROOT));
      } catch (IllegalArgumentException ignored) {
        return PrincipalType.USER;
      }
    }
    if (roles != null && roles.contains(ADMIN_ROLE)) {
      return PrincipalType.ADMIN;
    }
    return PrincipalType.USER;
  }

  private static Set<String> setOf(java.util.Collection<String> values) {
    if (values == null || values.isEmpty()) {
      return Set.of();
    }
    return Set.copyOf(values);
  }

  private static Set<String> splitRoles(String roles) {
    if (roles == null || roles.isBlank()) {
      return Set.of();
    }
    Set<String> parsed = new LinkedHashSet<>();
    Arrays.stream(roles.split(","))
        .map(String::trim)
        .filter(role -> !role.isEmpty())
        .forEach(parsed::add);
    return Set.copyOf(parsed);
  }
}
