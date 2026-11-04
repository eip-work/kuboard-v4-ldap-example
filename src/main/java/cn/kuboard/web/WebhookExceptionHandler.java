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
    log.warn("bad request: {} - {}", e.getClass().getSimpleName(), e.getMessage());
    return ResponseEntity.badRequest()
        .body(KuboardWebhookResponse.error(KuboardWebhookResponse.INTERNAL_SERVER_ERROR, "BadRequest", null));
  }

  @ExceptionHandler(Exception.class)
  public KuboardWebhookResponse<Void> handleUnexpected(Exception e) {
    // 只记录类型 + 堆栈；详细信息留在服务端日志，不返回给调用方
    log.error("unexpected error: {}", e.getClass().getName(), e);
    return KuboardWebhookResponse.error(KuboardWebhookResponse.INTERNAL_SERVER_ERROR, "InternalError", null);
  }
}