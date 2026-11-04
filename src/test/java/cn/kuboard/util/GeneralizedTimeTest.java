package cn.kuboard.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Date;

import org.junit.jupiter.api.Test;

class GeneralizedTimeTest {

  @Test
  void parse_utc() {
    assertThat(GeneralizedTime.parse("20240102030405Z"))
        .isEqualTo(Date.from(Instant.parse("2024-01-02T03:04:05Z")));
  }

  @Test
  void parse_utcWithMillis() {
    assertThat(GeneralizedTime.parse("20240102030405.123Z"))
        .isEqualTo(Date.from(Instant.parse("2024-01-02T03:04:05.123Z")));
  }

  @Test
  void parse_withOffset() {
    assertThat(GeneralizedTime.parse("20240102120405+0800"))
        .isEqualTo(Date.from(Instant.parse("2024-01-02T04:04:05Z")));
  }

  @Test
  void parse_invalid_returnsNull() {
    assertThat(GeneralizedTime.parse("not-a-time")).isNull();
    assertThat(GeneralizedTime.parse("")).isNull();
    assertThat(GeneralizedTime.parse("   ")).isNull();
    assertThat(GeneralizedTime.parse(null)).isNull();
  }
}