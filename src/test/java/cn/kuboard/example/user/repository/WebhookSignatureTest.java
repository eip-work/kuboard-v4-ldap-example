package cn.kuboard.example.user.repository;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * B4：HMAC 验签与响应签名。
 * <p>
 * 契约（与主仓库 {@code KuboardUserDetailsWebhook} + {@code KbHmacSigner} 逐字节对齐）：
 * <ul>
 *   <li>请求头 {@code X-Kuboard-Webhook-Signature: sha256=<hex>}，签名对象是<b>原始 JSON 字节</b>；</li>
 *   <li>响应头 {@code X-Kuboard-Webhook-Response-Signature: sha256=<hex>}，签名对象是<b>最终返回的字节</b>；</li>
 *   <li>只有 POST 签名，两个 GET 不签名；</li>
 *   <li>配置了 secret 就必须验签（fail-closed，失败 401）；未配置时完全不校验、不回带响应头。</li>
 * </ul>
 */
@SpringBootTest(properties = "kuboard.webhook.shared-secret=s3cr3t")
@AutoConfigureMockMvc
class WebhookSignatureTest extends EmbeddedLdapTestSupport {

  private static final String BASE = "/api/kuboard/example/ldap-users";
  private static final String BODY = "{\"username\":\"user01\",\"password\":\"password1\"}";
  private static final String SECRET = "s3cr3t";

  @Autowired
  private MockMvc mockMvc;

  private static String sign(byte[] body) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(SECRET.getBytes(UTF_8), "HmacSHA256"));
    return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
  }

  private MvcResult postSigned(String body, String signature) throws Exception {
    var request = post(BASE).contentType(MediaType.APPLICATION_JSON).content(body);
    if (signature != null) {
      request = request.header("X-Kuboard-Webhook-Signature", signature);
    }
    return mockMvc.perform(request).andReturn();
  }

  @Test
  void validSignature_passes_andResponseIsSigned() throws Exception {
    MvcResult result = postSigned(BODY, sign(BODY.getBytes(UTF_8)));
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    assertThat(result.getResponse().getContentAsString()).contains("\"code\":0");

    // 响应签名必须与"实际返回的字节"重新计算的结果一致（Kuboard 侧就是这么校验的）
    String responseSignature = result.getResponse().getHeader("X-Kuboard-Webhook-Response-Signature");
    assertThat(responseSignature).isNotNull();
    assertThat(responseSignature).isEqualTo(sign(result.getResponse().getContentAsByteArray()));
  }

  @Test
  void missingSignature_401() throws Exception {
    MvcResult result = postSigned(BODY, null);
    assertThat(result.getResponse().getStatus()).isEqualTo(401);
    assertThat(result.getResponse().getContentAsByteArray()).isEmpty();
  }

  @Test
  void wrongSignature_401() throws Exception {
    assertThat(postSigned(BODY, "sha256=deadbeef").getResponse().getStatus()).isEqualTo(401);
  }

  @Test
  void tamperedBody_401() throws Exception {
    // 用 user02 的 body 配上对 user01 body 的签名：验签必须在反序列化之前拦住
    String tampered = BODY.replace("user01", "user02");
    assertThat(postSigned(tampered, sign(BODY.getBytes(UTF_8))).getResponse().getStatus()).isEqualTo(401);
  }

  /** Kuboard 的 GET 不带签名，样例不能因此拒绝；GET 也不回带响应签名。 */
  @Test
  void getEndpoints_areNotSigned() throws Exception {
    MvcResult result = mockMvc.perform(get(BASE + "/user01")).andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    assertThat(result.getResponse().getContentAsString()).contains("\"code\":0");
    assertThat(result.getResponse().getHeader("X-Kuboard-Webhook-Response-Signature")).isNull();
  }

  /**
   * 额外用例（B2 §9.6 遗留）：malformed JSON 是"业务失败"，必须是 HTTP 200 + code=1。
   * 签名覆盖原始字节，因此这里仍要带正确签名才能走到解析分支。
   */
  @Test
  void malformedJson_withValidSignature_200AndCode1() throws Exception {
    String malformed = "{\"username\":\"user01\",";
    MvcResult result = postSigned(malformed, sign(malformed.getBytes(UTF_8)));
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    assertThat(result.getResponse().getContentAsString()).contains("\"code\":1");
    assertThat(result.getResponse().getHeader("X-Kuboard-Webhook-Response-Signature")).isNotNull();
  }
}