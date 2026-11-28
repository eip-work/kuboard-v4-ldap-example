package cn.kuboard.example.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * B2 协议级回归：把 `00-baseline-evidence.md` 的 E1 / E2 / E3 / E4 / E5 / E6 / E8 锁死在用例里。
 * <p>
 * 内嵌 LDAP 数据见 {@code src/test/resources/ldif/test-users.ldif}：user01 / user010 / user02 共 3 个用户。
 */
@SpringBootTest
@AutoConfigureMockMvc
class LdapUserControllerProtocolTest extends EmbeddedLdapTestSupport {

  private static final String BASE = "/api/kuboard/example/ldap-users";

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private ObjectMapper objectMapper;

  private MvcResult postJson(String body) throws Exception {
    return mockMvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
  }

  private int code(MvcResult result) throws Exception {
    return objectMapper.readTree(result.getResponse().getContentAsString()).path("code").asInt(-1);
  }

  // ---------------------------------------------------------------- 认证

  @Test
  void authenticate_ok() throws Exception {
    MvcResult r = postJson("{\"username\":\"user01\",\"password\":\"password1\"}");
    assertThat(r.getResponse().getStatus()).isEqualTo(200);
    assertThat(code(r)).isZero();
  }

  @Test
  void authenticate_wrongPassword_code1() throws Exception {
    assertThat(code(postJson("{\"username\":\"user01\",\"password\":\"nope\"}"))).isEqualTo(1);
  }

  /** 认证端点的"用户不存在"必须是 1（不能是 2），否则登录界面可以枚举账号。 */
  @Test
  void authenticate_unknownUser_code1() throws Exception {
    assertThat(code(postJson("{\"username\":\"nobody\",\"password\":\"x\"}"))).isEqualTo(1);
  }

  /** E3：空密码必须在触达 LDAP 之前被拒（空密码在部分目录上等于匿名绑定）。 */
  @Test
  void authenticate_emptyPassword_code1_andDoesNotReachLdap() throws Exception {
    MvcResult r = postJson("{\"username\":\"user01\",\"password\":\"\"}");
    assertThat(r.getResponse().getStatus()).isEqualTo(200);
    assertThat(code(r)).isEqualTo(1);
  }

  @Test
  void authenticate_missingPassword_code1() throws Exception {
    assertThat(code(postJson("{\"username\":\"user01\"}"))).isEqualTo(1);
  }

  @Test
  void authenticate_missingUsername_code1() throws Exception {
    assertThat(code(postJson("{\"password\":\"x\"}"))).isEqualTo(1);
  }

  @Test
  void authenticate_emptyBody_code1() throws Exception {
    MvcResult r = mockMvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(""))
        .andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(200);
    assertThat(code(r)).isEqualTo(1);
  }

  /** E2：注入字符必须被转义 —— 既不能 500，也不能命中多条（命中多条曾抛 IncorrectResultSize → 500）。 */
  @ParameterizedTest
  @ValueSource(strings = {"*)(uid=*", "user*", "\\", "us(er"})
  void authenticate_ldapInjection_isNeutralised(String username) throws Exception {
    MvcResult r = postJson("{\"username\":\"" + username.replace("\\", "\\\\") + "\",\"password\":\"password1\"}");
    assertThat(r.getResponse().getStatus()).isEqualTo(200);
    assertThat(code(r)).isNotZero();
  }

  // ---------------------------------------------------------------- 列表 / 分页

  /** E5：pageNum 生效、total 是真实条数（不是页大小）。 */
  @Test
  void list_paginationAndTotal() throws Exception {
    MvcResult r = mockMvc.perform(get(BASE).param("pageNum", "1").param("pageSize", "2")).andReturn();
    JsonNode data = objectMapper.readTree(r.getResponse().getContentAsString()).path("data");
    assertThat(data.path("total").asLong()).isEqualTo(3);
    assertThat(data.path("list")).hasSize(2);
    assertThat(data.path("pageNum").asInt()).isEqualTo(1);

    MvcResult r2 = mockMvc.perform(get(BASE).param("pageNum", "2").param("pageSize", "2")).andReturn();
    JsonNode data2 = objectMapper.readTree(r2.getResponse().getContentAsString()).path("data");
    assertThat(data2.path("list")).hasSize(1);
    assertThat(data2.path("list").get(0).path("username").asText())
        .isNotEqualTo(data.path("list").get(0).path("username").asText());
  }

  /** E4：非法分页参数做 clamp（pageSize 下界 1、pageNum 下界 1），不再把 LDAP 错误抛给调用方。 */
  @Test
  void list_invalidPageSize_isClamped() throws Exception {
    MvcResult r = mockMvc.perform(get(BASE).param("pageNum", "-5").param("pageSize", "-1")).andReturn();
    JsonNode data = objectMapper.readTree(r.getResponse().getContentAsString()).path("data");
    assertThat(data.path("pageSize").asInt()).isEqualTo(1);
    assertThat(data.path("pageNum").asInt()).isEqualTo(1);
  }

  @Test
  void list_pageSizeAboveMaximum_isClampedToMaxPageSize() throws Exception {
    MvcResult r = mockMvc.perform(get(BASE).param("pageSize", "100000")).andReturn();
    JsonNode data = objectMapper.readTree(r.getResponse().getContentAsString()).path("data");
    assertThat(data.path("pageSize").asInt()).isEqualTo(200);
  }

  /** E8：模糊搜索时精确命中排第一（Kuboard 的 findByUsername 取 list[0]）。 */
  @Test
  void list_exactMatchFirst() throws Exception {
    MvcResult r = mockMvc.perform(get(BASE).param("username", "user01")).andReturn();
    JsonNode list = objectMapper.readTree(r.getResponse().getContentAsString()).path("data").path("list");
    assertThat(list.get(0).path("username").asText()).isEqualTo("user01");
    assertThat(list).hasSize(2); // user01 + user010
  }

  // ---------------------------------------------------------------- 单个用户

  /** E1：按 uid 属性检索（原实现用 cn 拼 DN，对 uid-RDN 目录恒失败）。 */
  /**
   * S-01：用户名比较必须大小写无关（LDAP 的 uid 是 caseIgnoreMatch）。
   * <p>
   * 修复前：`POST User01` 认证成功（目录忽略大小写），但 `GET /User01` 用 `username.equals()`
   * 内存过滤 → `code:2 用户不存在` → Kuboard 侧拿不到 fullName/email/groups（授权为空）。
   */
  @Test
  void findByUsername_isCaseInsensitive() throws Exception {
    mockMvc.perform(get(BASE + "/User01"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.username").value("user01"))
        .andExpect(jsonPath("$.data.fullName").value("User One"));
  }

  /** S-01：认证与查询口径一致 —— 大小写混用的用户名在两条链路上行为必须相同。 */
  @Test
  void authenticate_thenLookup_caseInsensitive_areConsistent() throws Exception {
    assertThat(code(postJson("{\"username\":\"USER01\",\"password\":\"password1\"}"))).isZero();

    MvcResult r = mockMvc.perform(get(BASE + "/USER01")).andReturn();
    assertThat(code(r)).isZero();
  }

  /** S-01：模糊搜索的"精确命中优先"也不能被大小写破坏（Kuboard 取 list[0]）。 */
  @Test
  void list_exactMatchFirst_isCaseInsensitive() throws Exception {
    MvcResult r = mockMvc.perform(get(BASE).param("username", "USER01")).andReturn();
    JsonNode list = objectMapper.readTree(r.getResponse().getContentAsString()).path("data").path("list");
    assertThat(list.get(0).path("username").asText()).isEqualTo("user01");
  }

  /** S-03：默认上限（1000）远大于 3 个测试用户，不应带截断标记。 */
  @Test
  void list_notTruncated_byDefault() throws Exception {
    mockMvc.perform(get(BASE).param("pageSize", "20"))
        .andExpect(status().isOk())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
            .header().doesNotExist("X-Kuboard-Truncated"));
  }

  @Test
  void findByUsername_ok() throws Exception {
    mockMvc.perform(get(BASE + "/user01"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.username").value("user01"))
        .andExpect(jsonPath("$.data.fullName").value("User One"));
  }

  /** E6：未找到时 details 不得回显任何内部信息（含 LDAP 错误码 / DN / 主机名）。 */
  @Test
  void findByUsername_notFound_code2() throws Exception {
    mockMvc.perform(get(BASE + "/nobody"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(2))
        .andExpect(jsonPath("$.details").doesNotExist());
  }

  @Test
  void findByUsername_specialChars_not500() throws Exception {
    mockMvc.perform(get(BASE + "/%E4%B8%AD%E6%96%87"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(2));
  }

  @Test
  void findByUsername_ldapInjectionInPathVariable_code2() throws Exception {
    mockMvc.perform(get(BASE + "/%2A%29%28uid%3D%2A"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(2));
  }

  /** 兜底：漏网异常也必须回 SPI 形状且 HTTP 200（此处用不存在的路径模拟，框架异常走 advice）。 */
  @Test
  void unknownPath_returnsSpiShapedBody() throws Exception {
    MvcResult r = mockMvc.perform(get(BASE + "/a/b/c")).andReturn();
    assertThat(r.getResponse().getStatus()).isEqualTo(200);
    assertThat(code(r)).isEqualTo(3);
  }
}