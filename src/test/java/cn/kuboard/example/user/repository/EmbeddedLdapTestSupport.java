package cn.kuboard.example.user.repository;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;

/**
 * 内嵌 LDAP 测试基类：静态初始化块保证在 Spring 上下文创建（以及 @DynamicPropertySource 求值）之前完成启动与灌数据。
 */
abstract class EmbeddedLdapTestSupport {

  static final String BASE_DN = "dc=kuboard,dc=cn";

  private static final int PORT;

  static {
    try (InputStream in = EmbeddedLdapTestSupport.class.getResourceAsStream("/ldif/test-users.ldif")) {
      if (in == null) {
        throw new IllegalStateException("classpath:/ldif/test-users.ldif not found");
      }
      String ldif = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(BASE_DN);
      config.setSchema(null); // 关闭 schema 校验：测试里可能塞 memberOf / 自定义属性
      InMemoryDirectoryServer server = new InMemoryDirectoryServer(config);
      server.addEntries(ldif);   // 必须在 startListening 之前：base entry 也在 LDIF 里
      server.startListening();   // 端口传 0 -> 系统分配
      PORT = server.getListenPort();
      Runtime.getRuntime().addShutdownHook(new Thread(() -> server.shutDown(true)));
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  @DynamicPropertySource
  static void ldapProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.ldap.urls", () -> "ldap://localhost:" + PORT);
    registry.add("spring.ldap.base", () -> "ou=users," + BASE_DN);
    registry.add("spring.ldap.username", () -> "cn=admin," + BASE_DN);
    registry.add("spring.ldap.password", () -> "adminpwd");
  }
}