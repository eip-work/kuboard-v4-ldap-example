package cn.kuboard.util;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Date;

/**
 * LDAP 通用时间（RFC 4517）解析：
 * <ul>
 *   <li>{@code 20240102030405Z}（OpenLDAP 的 createTimestamp）</li>
 *   <li>{@code 20240102030405.123Z}（带小数秒）</li>
 *   <li>{@code 20240102120405+0800}（带时区偏移；AD 的 whenCreated 也常见这种写法）</li>
 * </ul>
 * 解析失败返回 {@code null} —— 时间字段是"锦上添花"，不能因为格式怪就让登录失败。
 */
public final class GeneralizedTime {

  private static final DateTimeFormatter UTC_NO_OFFSET = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

  private static final DateTimeFormatter OFFSET = DateTimeFormatter.ofPattern("yyyyMMddHHmmssXX");

  private static final String ZULU = "Z";

  private GeneralizedTime() {
  }

  public static Date parse(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String value = raw.trim();
    try {
      if (value.endsWith(ZULU)) {
        String body = value.substring(0, value.length() - ZULU.length());
        int dot = body.indexOf('.');
        String main = dot < 0 ? body : body.substring(0, dot);
        int millis = 0;
        if (dot >= 0) {
          String fraction = (body.substring(dot + 1) + "000").substring(0, 3);
          millis = Integer.parseInt(fraction);
        }
        return Date.from(
            LocalDateTime.parse(main, UTC_NO_OFFSET).toInstant(ZoneOffset.UTC).plusMillis(millis));
      }
      return Date.from(OffsetDateTime.parse(value, OFFSET).toInstant());
    } catch (RuntimeException e) {
      return null;
    }
  }
}
