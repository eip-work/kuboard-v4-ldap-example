package cn.kuboard.example.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * S-03 回归：{@code ldap.max-results} 截断必须**显式**透出。
 * <p>
 * 内嵌目录有 3 个用户（user01 / user010 / user02），这里把上限压到 2：
 * <ul>
 *   <li>{@code total} 只会是 2（被截断，不是真实总数）；</li>
 *   <li>响应必须带 {@code X-Kuboard-Truncated: true}，让调用方知道「还有人没显示」；</li>
 *   <li>深分页（pageNum=2）必然为空，证明被截掉的用户翻不到（这正是必须打标记的原因）。</li>
 * </ul>
 * 修复前：只有服务端一条 WARN，响应里毫无痕迹 —— 上限之外的用户对 Kuboard 永久不可见，
 * 而运维以为「目录里就这么多人」。
 */
@SpringBootTest(properties = "ldap.max-results=2")
@AutoConfigureMockMvc
class LdapMaxResultsTruncationTest extends EmbeddedLdapTestSupport {

  private static final String BASE = "/api/kuboard/example/ldap-users";

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private ObjectMapper objectMapper;

  @Test
  void list_whenResultHitsMaxResults_isMarkedTruncated() throws Exception {
    mockMvc.perform(get(BASE).param("pageNum", "1").param("pageSize", "20"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Kuboard-Truncated", "true"))
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.total").value(2))
        .andExpect(jsonPath("$.data.list.length()").value(2));
  }

  @Test
  void list_searchTermAlsoMarkedTruncated() throws Exception {
    mockMvc.perform(get(BASE).param("username", "user"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Kuboard-Truncated", "true"));
  }

  /** 被截掉的用户（user02，排序在第 3 位）无法通过翻页拿到 —— 标记存在的正当理由。 */
  @Test
  void list_deepPageIsEmpty_showingWhyMarkerMatters() throws Exception {
    var result = mockMvc.perform(get(BASE).param("pageNum", "2").param("pageSize", "2"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Kuboard-Truncated", "true"))
        .andReturn();
    JsonNode data = objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    assertThat(data.path("total").asLong()).isEqualTo(2);
    assertThat(data.path("list")).isEmpty();
  }

  /** 单用户端点不受 max-results 影响（它用 countLimit(2) 自己的上限）。 */
  @Test
  void findByUsername_stillWorksBeyondListLimit() throws Exception {
    mockMvc.perform(get(BASE + "/user02"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.username").value("user02"));
  }
}
