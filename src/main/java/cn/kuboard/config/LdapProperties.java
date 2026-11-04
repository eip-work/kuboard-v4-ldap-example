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
}