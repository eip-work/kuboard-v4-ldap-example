package cn.kuboard.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

/**
 * LDAP 查询相关的可调参数。
 * <p>
 * 过滤器模板里的 {@code %s} 会被 {@code LdapEncoder.filterEncode} 转义后的值替换，
 * 因此模板本身不要出现调用方可控的内容（否则等于把注入入口搬到配置里）。
 * <p>
 * 注意前缀是 {@code ldap}，与 Spring Boot 自带的 {@code spring.ldap}（连接参数）不是同一个东西。
 */
@Data
@ConfigurationProperties(prefix = "ldap")
public class LdapProperties {

  /** 精确匹配（认证 / 查单个用户），必须且只能包含一个 %s */
  private String userFilter = "(&(objectClass=inetOrgPerson)(uid=%s))";

  /** 模糊搜索（用户列表），必须且只能包含一个 %s */
  private String userSearchFilter = "(&(objectClass=inetOrgPerson)(uid=*%s*))";

  /** 空搜索词时使用的过滤器 */
  private String listAllFilter = "(objectClass=inetOrgPerson)";

  /** 单次搜索返回条目上限（防止大目录把内存打爆；超限时 total 会被截断，日志有 WARN） */
  private int maxResults = 1000;

  /** 单页上限，防止调用方传超大 pageSize */
  private int maxPageSize = 200;

  /** 属性映射：换目录（AD）时改这里，同时记得改 user-filter / user-search-filter 里的属性名 */
  private Attrs attrs = new Attrs();

  /**
   * 组检索根（<b>绝对 DN</b>）；留空则从 {@code spring.ldap.base} 推导
   * （{@code ou=users,dc=x} -> {@code ou=groups,dc=x}）。
   * <p>
   * 也可以写成相对形式（如 {@code ou=Groups}），此时会被补上 {@code spring.ldap.base} 的目录后缀。
   * 推导失败（或配置为空且推导不出来）时反向查组自动关闭，返回空组而不是抛异常。
   */
  private String groupSearchBase = "";

  /** 反向查组过滤器模板：每个 {@code %s} 都会被替换成转义后的用户 DN */
  private String groupFilter = "(|(member=%s)(uniqueMember=%s))";

  /** 组名取哪个属性（反向查组时用于从组条目里取名） */
  private String groupNameAttribute = "cn";

  /** 组来源：auto（默认：先属性、属性为空再反查）/ attribute / reverse / none */
  private GroupSource groupSource = GroupSource.auto;

  @Data
  public static class Attrs {

    /** 用户名属性（OpenLDAP: uid / AD: sAMAccountName） */
    private String username = "uid";

    /** 全名属性（OpenLDAP: cn / AD: displayName） */
    private String fullName = "cn";

    /** 邮箱属性（AD 与 OpenLDAP 通常都是 mail） */
    private String email = "mail";

    /** 组属性（AD / 装了 memberof overlay 的目录：memberOf）；为空则不读属性 */
    private String groups = "memberOf";

    /** 创建时间属性（OpenLDAP: createTimestamp / AD: whenCreated） */
    private String createTime = "createTimestamp";
  }

  public enum GroupSource {
    auto, attribute, reverse, none
  }
}