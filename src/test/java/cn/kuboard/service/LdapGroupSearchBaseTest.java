package cn.kuboard.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 反向查组的 base 推导规则 —— B3 的实现与计划书不同（见 batch-03 §9），这里用纯单元测试把规则钉住。
 */
class LdapGroupSearchBaseTest {

  @Test
  void derivesGroupsSubtreeFromUsersBase() {
    assertThat(LdapGroupResolver.resolveGroupSearchBase("", "ou=users,dc=kuboard,dc=cn"))
        .isEqualTo("ou=groups,dc=kuboard,dc=cn");
    assertThat(LdapGroupResolver.resolveGroupSearchBase(null, "OU=Users,dc=example,dc=com"))
        .isEqualTo("ou=groups,dc=example,dc=com");
  }

  @Test
  void configuredAbsoluteBaseWins() {
    assertThat(LdapGroupResolver.resolveGroupSearchBase("ou=Groups,dc=corp,dc=example,dc=com",
        "ou=Users,dc=corp,dc=example,dc=com"))
        .isEqualTo("ou=Groups,dc=corp,dc=example,dc=com");
  }

  @Test
  void configuredRelativeBase_getsDirectorySuffix() {
    assertThat(LdapGroupResolver.resolveGroupSearchBase("ou=Groups", "ou=users,dc=kuboard,dc=cn"))
        .isEqualTo("ou=Groups,dc=kuboard,dc=cn");
  }

  @Test
  void underivableBase_disablesReverseSearch() {
    // base 不是 ou=users 结构（例如 AD 直接以 dc= 为 base）：不猜，交给显式配置
    assertThat(LdapGroupResolver.resolveGroupSearchBase("", "dc=kuboard,dc=cn")).isEmpty();
    assertThat(LdapGroupResolver.resolveGroupSearchBase(null, "dc=kuboard")).isEmpty();
    assertThat(LdapGroupResolver.resolveGroupSearchBase(null, "")).isEmpty();
  }
}