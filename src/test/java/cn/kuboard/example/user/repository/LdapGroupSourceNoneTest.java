package cn.kuboard.example.user.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import cn.kuboard.service.LdapUserService;

/** 关掉组解析：{@code groups} 必须是 {@code null}（序列化时被 NON_NULL 省略），而不是空数组。 */
@SpringBootTest(properties = "ldap.group-source=none")
class LdapGroupSourceNoneTest extends EmbeddedLdapTestSupport {

  @Autowired
  private LdapUserService ldapUserService;

  @Test
  void groups_disabled() {
    assertThat(ldapUserService.findByUsername("user01").getGroups()).isNull();
  }
}