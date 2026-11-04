package cn.kuboard.example.user.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import cn.kuboard.service.LdapUserService;

/**
 * 属性来源的组解析（AD 的 {@code memberOf} 场景）。
 * <p>
 * 内嵌目录没有 memberof overlay，所以把 {@code description}（LDIF 里存的就是组 DN）当 memberOf 用：
 * 验证的是"属性值里的组 DN 要取 RDN 作为组名"这条逻辑。
 */
@SpringBootTest(properties = {
    "ldap.group-source=attribute",
    "ldap.attrs.groups=description"
})
class LdapGroupSourceAttributeTest extends EmbeddedLdapTestSupport {

  @Autowired
  private LdapUserService ldapUserService;

  @Test
  void groupDn_isConvertedToName() {
    assertThat(ldapUserService.findByUsername("user01").getGroups()).containsExactly("ops");
  }
}