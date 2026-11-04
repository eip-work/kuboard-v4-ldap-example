package cn.kuboard.example.user.repository.controller;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.ldap.AuthenticationException;
import org.springframework.ldap.NamingException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cn.kuboard.service.LdapUserService;
import cn.kuboard.webhook.common.KuboardWebhookPage;
import cn.kuboard.webhook.common.KuboardWebhookResponse;
import cn.kuboard.webhook.user.KuboardWebhookAuthenticateRequest;
import cn.kuboard.webhook.user.KuboardWebhookUser;
import cn.kuboard.webhook.user.KuboardWebhookUserSpi;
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
 * 错误码约定（见 {@link KuboardWebhookResponse}）：
 * <ul>
 *   <li>{@code 1} 认证失败 —— 含空/缺凭据、密码错误、用户不存在（不向登录界面暴露账号是否存在）</li>
 *   <li>{@code 2} 用户未找到 —— 仅 GET 单个用户</li>
 *   <li>{@code 3} 服务端错误 —— 目录不可达 / 超时 / 协议错误；details 一律为空，细节只进服务端日志</li>
 * </ul>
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
public class LdapUserController implements KuboardWebhookUserSpi {

  private final LdapUserService ldapUserService;

  @Override
  @Operation(summary = "用户认证", description = "通过用户名、密码进行认证")
  @ApiResponses(value = {
      @ApiResponse(responseCode = "200", description = """
          Http 状态码为 200 时，代表此接口正常执行。认证是否成功，需要通过响应报文的 code 字段做进一步判断。
          """)
  })
  @PostMapping("")
  public KuboardWebhookResponse<Void> authenticate(
      @RequestBody(required = false) KuboardWebhookAuthenticateRequest request) {

    String username = request == null ? null : request.getUsername();
    String password = request == null ? null : request.getPassword();

    // 必须在触达 LDAP 之前拦掉：空密码在部分目录上会被当作匿名绑定直接通过（认证绕过）
    if (!StringUtils.hasText(username) || password == null || password.isEmpty()) {
      log.info("authenticate rejected: empty username or password");
      return authenticationFailed();
    }

    try {
      ldapUserService.authenticate(username, password);
      log.info("authenticate success: {}", username);
      return KuboardWebhookResponse.success(null);
    } catch (EmptyResultDataAccessException e) {
      // 用户不存在也按"认证失败"返回，避免向登录界面泄露"账号是否存在"
      log.info("authenticate failed: user not found: {}", username);
      return authenticationFailed();
    } catch (AuthenticationException e) {
      log.info("authenticate failed: bad credentials: {}", username);
      return authenticationFailed();
    } catch (IncorrectResultSizeDataAccessException e) {
      // 精确过滤器下不该出现（目录里 uid 重复时才会）：按认证失败处理，不暴露细节
      log.warn("authenticate failed: ambiguous user entry: {}", username);
      return authenticationFailed();
    } catch (DataAccessException | NamingException e) {
      // 目录故障：只记堆栈，不外泄（NamingException 是 Spring LDAP 的运行时异常，不继承 DataAccessException）
      log.error("authenticate error: {}", username, e);
      return internalError();
    }
  }

  @Override
  @Operation(summary = "查询用户列表", description = "在 Kuboard 用户列表界面查询 webhook 用户库的用户列表信息时，将调用此接口。")
  @GetMapping("")
  public KuboardWebhookResponse<KuboardWebhookPage<KuboardWebhookUser>> list(
      @Parameter(description = "当前分页") @RequestParam(value = "pageNum", defaultValue = "1") int pageNum,
      @Parameter(description = "分页大小") @RequestParam(value = "pageSize", defaultValue = "20") int pageSize,
      @Parameter(description = "用户名，支持模糊查询")
      @RequestParam(value = "username", required = false, defaultValue = "") String username) {
    try {
      return KuboardWebhookResponse.success(ldapUserService.list(pageNum, pageSize, username));
    } catch (DataAccessException | NamingException e) {
      log.error("list users error", e);
      return internalError();
    }
  }

  @Override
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