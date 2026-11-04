package cn.kuboard.web;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Kuboard -> webhook 的 HMAC-SHA256 校验 / 生成。
 * <p>
 * 与 Kuboard 侧 {@code KbHmacSigner} 的约定一致：<b>signature = "sha256=" + hex(HMAC-SHA256(rawBody, secret))</b>，
 * 十六进制小写，签名对象是"原始字节"而不是反序列化后再序列化的结果。
 * <p>
 * 未配置 {@code kuboard.webhook.shared-secret} 时：{@link #verify} 恒为 true（向后兼容旧部署），
 * {@link #sign} 返回 null（调用方据此决定不回带响应签名头）。
 */
@Component
public class WebhookSignatureVerifier {

  /** 请求头：Kuboard 只在 POST（认证）上携带，两个 GET 不签名。 */
  public static final String HEADER_REQUEST_SIGNATURE = "X-Kuboard-Webhook-Signature";

  /** 响应头：可选回带；Kuboard 在配置了 secret 时校验，未携带则 fail-open + WARN。 */
  public static final String HEADER_RESPONSE_SIGNATURE = "X-Kuboard-Webhook-Response-Signature";

  private static final String ALGORITHM = "HmacSHA256";
  private static final String PREFIX = "sha256=";

  private final String secret;

  public WebhookSignatureVerifier(@Value("${kuboard.webhook.shared-secret:}") String secret) {
    this.secret = secret == null ? "" : secret.trim();
  }

  public boolean isEnabled() {
    return StringUtils.hasText(secret);
  }

  /** 恒定时间比较；未配置 secret 时恒为 true。header 允许前后空白。 */
  public boolean verify(byte[] body, String header) {
    if (!isEnabled()) {
      return true;
    }
    if (!StringUtils.hasText(header)) {
      return false;
    }
    String expected = sign(body);
    return MessageDigest.isEqual(expected.getBytes(UTF_8), header.trim().getBytes(UTF_8));
  }

  /** 未配置 secret 时返回 null（调用方据此决定是否回带响应头）。 */
  public String sign(byte[] body) {
    if (!isEnabled()) {
      return null;
    }
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(secret.getBytes(UTF_8), ALGORITHM));
      byte[] digest = mac.doFinal(body == null ? new byte[0] : body);
      return PREFIX + HexFormat.of().formatHex(digest);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HmacSHA256 unavailable on this platform", e);
    }
  }
}