package cn.kuboard.web;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import cn.kuboard.webhook.common.KuboardWebhookResponse;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;

/**
 * 兜底：任何未被控制器处理的异常都必须返回 SPI 形状（{code,message,details}），
 * 绝不能吐 Spring 默认的 {"timestamp","status","error","path"} —— Kuboard 不解析非 2xx 的 body，
 * 会直接把整个 webhook 判成 {@code WebhookError}（502）。
 * <p>
 * 同时保证 details 里不出现 LDAP 错误码 / 主机名 / DN 等内部信息：只记服务端日志。
 */
@Slf4j
@RestControllerAdvice
public class WebhookExceptionHandler {

  @ExceptionHandler({MethodArgumentNotValidException.class, ConstraintViolationException.class,
      MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
      HttpMessageNotReadableException.class})
  public ResponseEntity<KuboardWebhookResponse<Void>> handleBadRequest(Exception e) {
    // 注意：认证端点的 body 解析已改到控制器内部（需要原始字节做 HMAC 校验），不再走这里的
    // HttpMessageNotReadableException 分支；本分支只用于 GET 的参数类异常。
    // 状态码仍为 200：Kuboard 不解析非 2xx 的 body，会把整个 webhook 判成 502「WebhookError」。
    // code 取 1（认证失败）而不是 3（服务端错误）：参数错误是调用方问题，用 1 才不会让用户看到
    // 「服务异常，请联系管理员」，也与 authenticate 内部"业务失败一律 code=1"的口径一致。
    log.warn("bad request: {} - {}", e.getClass().getSimpleName(), e.getMessage());
    return ResponseEntity.ok()
        .body(KuboardWebhookResponse.error(KuboardWebhookResponse.AUTHENTICATION_FAILED, "BadRequest", null));
  }

  @ExceptionHandler(Exception.class)
  public KuboardWebhookResponse<Void> handleUnexpected(Exception e) {
    // 只记录类型 + 堆栈；详细信息留在服务端日志，不返回给调用方
    log.error("unexpected error: {}", e.getClass().getName(), e);
    return KuboardWebhookResponse.error(KuboardWebhookResponse.INTERNAL_SERVER_ERROR, "InternalError", null);
  }
}