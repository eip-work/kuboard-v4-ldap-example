package cn.kuboard.example.user.repository;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class LdapUserControllerSmokeTest extends EmbeddedLdapTestSupport {

  @Autowired
  private MockMvc mockMvc;

  @Test
  void authenticate_withValidCredentials_returnsCode0() throws Exception {
    mockMvc.perform(post("/api/kuboard/example/ldap-users")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"user01\",\"password\":\"password1\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0));
  }

  /**
   * 保护"列表端点仍可用"：Boot 3.5 起 MVC 会对带约束的 handler 参数做内建校验，
   * 而 {@code @Min} 放在覆盖 SPI 接口方法的实现上是非法配置（HV000151）—— 该用例用于防止回归。
   */
  @Test
  void list_withPagingParams_returnsCode0() throws Exception {
    mockMvc.perform(get("/api/kuboard/example/ldap-users")
            .param("pageNum", "1")
            .param("pageSize", "2"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value(0))
        .andExpect(jsonPath("$.data.list").isArray())
        .andExpect(jsonPath("$.data.list[0].username").exists());
  }
}