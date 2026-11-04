package cn.kuboard.example.user.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import cn.kuboard.service.LdapUserService;
import cn.kuboard.webhook.user.KuboardWebhookUser;

/**
 * AD 风格配置的集成验证：过滤器与属性名全部换成 {@code sAMAccountName / displayName}（LDIF 里已塞同名属性），
 * 组用属性模式（{@code description} 当 memberOf）。
 * <p>
 * 这一组断言就是"样例真的能改成你自己的目录"的证明 —— 代码不动，只改配置。
 */
@SpringBootTest(properties = {
    "ldap.user-filter=(&(objectClass=inetOrgPerson)(sAMAccountName=%s))",
    "ldap.user-search-filter=(&(objectClass=inetOrgPerson)(sAMAccountName=*%s*))",
    "ldap.attrs.username=sAMAccountName",
    "ldap.attrs.full-name=displayName",
    "ldap.attrs.email=mail",
    "ldap.attrs.groups=description",
    "ldap.group-source=attribute"
})
class LdapAttributesConfigTest extends EmbeddedLdapTestSupport {

  @Autowired
  private LdapUserService ldapUserService;

  @Test
  void lookup_usesConfiguredFilterAndAttributeNames() {
    KuboardWebhookUser user = ldapUserService.findByUsername("user01");

    assertThat(user.getUsername()).isEqualTo("user01");
    assertThat(user.getFullName()).isEqualTo("User One");
    assertThat(user.getEmail()).isEqualTo("user01@example.com");
    assertThat(user.getGroups()).containsExactly("ops");
  }

  @Test
  void search_usesConfiguredSearchFilter() {
    assertThat(ldapUserService.search("user"))
        .extracting(KuboardWebhookUser::getUsername)
        .containsExactlyInAnyOrder("user01", "user010", "user02");
  }
}