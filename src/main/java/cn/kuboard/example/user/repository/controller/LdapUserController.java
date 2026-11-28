package cn.kuboard.example.user.repository.controller;

import java.io.IOException;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.ldap.AuthenticationException;
import org.springframework.ldap.NamingException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.kuboard.service.LdapUserService;
import cn.kuboard.web.WebhookSignatureVerifier;
import cn.kuboard.webhook.common.KuboardWebhookPage;
import cn.kuboard.webhook.common.KuboardWebhookResponse;
import cn.kuboard.webhook.user.KuboardWebhookAuthenticateRequest;
import cn.kuboard.webhook.user.KuboardWebhookUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * SPI 的 HTTP 适配层：只负责参数整形、错误码映射与日志脱敏，查询逻辑全在 {@link LdapUserService}。
 * <p>
 * 协议以 {@code cn.kuboard.webhook.user.KuboardWebhookUserSpi} 为准；本实现类<b>不直接 implements</b>
 * 该接口 —— 认证端点需要读取<b>原始字节</b>（HMAC 签名对象是 Kuboard 发出的原始 JSON，反序列化再序列化
 * 会改变字节），并按"最终返回字节"回带响应签名，因此 {@code authenticate} 的入参 / 返回值与 SPI 接口
 * 声明不同（{@code byte[]} / {@code ResponseEntity<byte[]>}）。两个 GET 端点与接口签名保持一致。
 * <p>
 * 错误码约定（见 {@link KuboardWebhookResponse}）：
 * <ul>
 *   <li>{@code 1} 认证失败 —— 含空/缺凭据、密码错误、用户不存在（不向登录界面暴露账号是否存在）</li>
 *   <li>{@code 2} 用户未找到 —— 仅 GET 单个用户</li>
 *   <li>{@code 3} 服务端错误 —— 目录不可达 / 超时 / 协议错误；details 一律为空，细节只进服务端日志</li>
 * </ul>
 * 业务结果一律 HTTP 200 + {@code code}（Kuboard 不解析非 2xx 的 body）；唯一例外是 HMAC 验签失败，
 * 返回 HTTP 401 —— 此时 Kuboard 会显示 502「WebhookError」，提示运维去核对两边的共享密钥。
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/kuboard/example/ldap-users", produces = "application/json; charset=UTF-8")
@Tag(name = "KuboardWebhookUserSpi", description = """
  Kuboard 通过此 webhook 可以使用外部的用户信息进行认证。
  * 关于用户信息：
    * 如果 Kuboard 内建用户库与外部用户库中存在同名用户，将优先使用 Kuboard 内建用户库中的用户信息；
    * Kuboard 不会对外部用户库中的信息进行缓存或者同步，如果此服务出现故障，将导致对应的用户无法登录 Kuboard；
  * 关于用户组：
    * 可以使用外部用户库中的用户-用户组绑定信息（需要在 Kuboard 中存在同名用户组）；
    * 也可以在 Kuboard 中为用户额外配置用户组；
  * 关于角色：
    * 角色信息需在 Kuboard 中配置；
    * 用户组与角色的绑定信息需在 Kuboard 中配置；
   """)
public class LdapUserController {

  /**
   * 结果被 {@code ldap.max-results} 截断时回带的响应头。
   * <p>
   * 刻意不复用 {@link KuboardWebhookPage} 加字段：那是 Kuboard SPI 契约的逐字副本
   * （见 README「webhook/** 是上游副本，不要改」），加字段会与上游产生漂移。
   * 响应头对 Kuboard 无影响（它只读 body），但让运维与第三方调用方能识别「列表还有没显示的人」。
   */
  public static final String HEADER_TRUNCATED = "X-Kuboard-Truncated";

  private final LdapUserService ldapUserService;
  private final WebhookSignatureVerifier signatureVerifier;
  /** 由 Spring 注入（与 application.yaml 的 jackson 配置一致：NON_NULL + 时间格式）。 */
  private final ObjectMapper objectMapper;

  @Operation(summary = "用户认证", description = """
      通过用户名、密码进行认证。
      配置了 kuboard.webhook.shared-secret 时，必须先通过 X-Kuboard-Webhook-Signature 校验（失败返回 401）。
      Http 状态码为 200 时，代表此接口正常执行。认证是否成功，需要通过响应报文的 code 字段做进一步判断。
      """)
  @ApiResponses(value = {
      @ApiResponse(responseCode = "200", description = """
          Http 状态码为 200 时，代表此接口正常执行。认证是否成功，需要通过响应报文的 code 字段做进一步判断。
          """),
      @ApiResponse(responseCode = "401", description = """
          HMAC 验签失败（共享密钥不一致，或请求体被篡改）。响应体为空。
          """)
  })
  @PostMapping(value = "", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<byte[]> authenticate(
      @RequestBody(required = false) byte[] rawBody,
      @RequestHeader(value = WebhookSignatureVerifier.HEADER_REQUEST_SIGNATURE, required = false) String signature) {

    // 1) 验签（只有配置了 secret 才生效）：必须在反序列化之前 —— 签的是 Kuboard 发出的原始字节。
    //    日志只记长度，绝不记 body 内容（里面是明文密码）。
    if (!signatureVerifier.verify(rawBody, signature)) {
      log.warn("webhook signature verification failed (remote body length={})",
          rawBody == null ? 0 : rawBody.length);
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    // 2) 解析请求体。协议解析失败属于"业务失败"而不是 HTTP 错误：Kuboard 不解析非 2xx 的 body。
    KuboardWebhookAuthenticateRequest request = null;
    if (rawBody != null && rawBody.length > 0) {
      try {
        request = objectMapper.readValue(rawBody, KuboardWebhookAuthenticateRequest.class);
      } catch (IOException e) {
        log.warn("bad request body: {}", e.getMessage());
        return jsonResponse(authenticationFailed());
      }
    }

    String username = request == null ? null : request.getUsername();
    String password = request == null ? null : request.getPassword();

    // 必须在触达 LDAP 之前拦掉：空密码在部分目录上会被当作匿名绑定直接通过（认证绕过）
    if (!StringUtils.hasText(username) || password == null || password.isEmpty()) {
      log.info("authenticate rejected: empty username or password");
      return jsonResponse(authenticationFailed());
    }

    try {
      ldapUserService.authenticate(username, password);
      log.info("authenticate success: {}", username);
      return jsonResponse(KuboardWebhookResponse.success(null));
    } catch (EmptyResultDataAccessException e) {
      // 用户不存在也按"认证失败"返回，避免向登录界面泄露"账号是否存在"
      log.info("authenticate failed: user not found: {}", username);
      return jsonResponse(authenticationFailed());
    } catch (AuthenticationException e) {
      log.info("authenticate failed: bad credentials: {}", username);
      return jsonResponse(authenticationFailed());
    } catch (IncorrectResultSizeDataAccessException e) {
      // 精确过滤器下不该出现（目录里 uid 重复时才会）：按认证失败处理，不暴露细节
      log.warn("authenticate failed: ambiguous user entry: {}", username);
      return jsonResponse(authenticationFailed());
    } catch (DataAccessException | NamingException e) {
      // 目录故障：只记堆栈，不外泄（NamingException 是 Spring LDAP 的运行时异常，不继承 DataAccessException）
      log.error("authenticate error: {}", username, e);
      return jsonResponse(internalError());
    }
  }

  @Operation(summary = "查询用户列表", description = """
      在 Kuboard 用户列表界面查询 webhook 用户库的用户列表信息时，将调用此接口。
      命中数达到 ldap.max-results 上限时（结果可能被截断），响应带
      `X-Kuboard-Truncated: true` 头，此时 total 只是下界。
      """)
  @GetMapping("")
  public ResponseEntity<KuboardWebhookResponse<KuboardWebhookPage<KuboardWebhookUser>>> list(
      @Parameter(description = "当前分页") @RequestParam(value = "pageNum", defaultValue = "1") int pageNum,
      @Parameter(description = "分页大小") @RequestParam(value = "pageSize", defaultValue = "20") int pageSize,
      @Parameter(description = "用户名，支持模糊查询")
      @RequestParam(value = "username", required = false, defaultValue = "") String username) {
    try {
      LdapUserService.ListResult result = ldapUserService.list(pageNum, pageSize, username);
      ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
      if (result.truncated()) {
        // 只在真的顶到上限时才带这个头：调用方据此提示「还有结果没显示」，
        // 而不是把被截断的 total 当成真实总数（否则上限之外的用户永远翻不到）。
        builder.header(HEADER_TRUNCATED, "true");
      }
      return builder.body(KuboardWebhookResponse.success(result.page()));
    } catch (DataAccessException | NamingException e) {
      log.error("list users error", e);
      return ResponseEntity.ok(internalError());
    }
  }

  @Operation(summary = "获取用户详细信息", description = "Kuboard 界面完成登录时，将调用此接口获取用户的详细信息")
  @GetMapping("/{username}")
  public KuboardWebhookResponse<KuboardWebhookUser> findByUsername(
      @Parameter(description = "用户名") @PathVariable(name = "username") String username) {

    if (!StringUtils.hasText(username)) {
      return userNotFound();
    }
    try {
      return KuboardWebhookResponse.success(ldapUserService.findByUsername(username));
    } catch (EmptyResultDataAccessException e) {
      log.info("findByUsername not found: {}", username);
      return userNotFound();
    } catch (DataAccessException | NamingException e) {
      log.error("findByUsername error: {}", username, e);
      return internalError();
    }
  }

  /** 序列化 + 回带响应签名（签名必须签在"最终返回的字节"上）。 */
  private ResponseEntity<byte[]> jsonResponse(KuboardWebhookResponse<?> body) {
    byte[] bytes;
    try {
      bytes = objectMapper.writeValueAsBytes(body);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("failed to serialize webhook response", e);
    }
    ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
        .contentType(MediaType.parseMediaType("application/json;charset=UTF-8"));
    String responseSignature = signatureVerifier.sign(bytes);
    if (responseSignature != null) {
      builder.header(WebhookSignatureVerifier.HEADER_RESPONSE_SIGNATURE, responseSignature);
    }
    return builder.body(bytes);
  }

  private static KuboardWebhookResponse<Void> authenticationFailed() {
    return KuboardWebhookResponse.error(KuboardWebhookResponse.AUTHENTICATION_FAILED, "AuthenticationFailed", null);
  }

  private static <T> KuboardWebhookResponse<T> internalError() {
    return KuboardWebhookResponse.error(KuboardWebhookResponse.INTERNAL_SERVER_ERROR, "InternalError", null);
  }

  private static KuboardWebhookResponse<KuboardWebhookUser> userNotFound() {
    return KuboardWebhookResponse.error(KuboardWebhookResponse.USER_NOT_FOUND, "UserNotFound", null);
  }
}