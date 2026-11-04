package cn.kuboard.example.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import cn.kuboard.service.LdapUserService;
import cn.kuboard.webhook.user.KuboardWebhookUser;

/**
 * 默认配置（{@code ldap.group-source=auto}）下的组解析：内嵌目录没有 {@code memberOf}，
 * 必须自动降级到反向查组，且组名来自 {@code groupOfNames} 的 {@code member}。
 */
@SpringBootTest
@AutoConfigureMockMvc
class LdapGroupSourceAutoTest extends EmbeddedLdapTestSupport {

  @Autowired
  private LdapUserService ldapUserService;

  @Autowired
  private MockMvc mockMvc;

  @Test
  void user01_belongsToTestGroup_byReverseSearch() {
    KuboardWebhookUser user = ldapUserService.findByUsername("user01");
    assertThat(user.getGroups()).containsExactly("test-group");
  }

  @Test
  void user02_belongsToOps_byReverseSearch() {
    assertThat(ldapUserService.findByUsername("user02").getGroups()).containsExactly("ops");
  }

  @Test
  void email_isMapped() {
    assertThat(ldapUserService.findByUsername("user01").getEmail()).isEqualTo("user01@example.com");
  }

  /** 线上格式：groups 只含目录里真实存在的组（B3 之前是硬编码的 test-group + group1）。 */
  @Test
  void findByUsername_json_containsOnlyRealGroups() throws Exception {
    mockMvc.perform(get("/api/kuboard/example/ldap-users/user01"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.groups").value(org.hamcrest.Matchers.contains("test-group")))
        .andExpect(jsonPath("$.data.email").value("user01@example.com"))
        // 内嵌目录会给每个条目自动生成 createTimestamp（操作属性），这里顺带验证通用时间解析 + 序列化格式
        .andExpect(jsonPath("$.data.createTime")
            .value(org.hamcrest.Matchers.matchesPattern("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}.*")));
  }
}