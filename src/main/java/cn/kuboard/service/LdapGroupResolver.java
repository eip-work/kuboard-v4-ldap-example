package cn.kuboard.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;

import org.springframework.boot.autoconfigure.ldap.LdapConnectionDetails;
import org.springframework.dao.DataAccessException;
import org.springframework.ldap.core.AttributesMapper;
import org.springframework.ldap.core.LdapTemplate;
import org.springframework.ldap.core.support.LdapContextSource;
import org.springframework.ldap.query.LdapQueryBuilder;
import org.springframework.ldap.support.LdapEncoder;
import org.springframework.ldap.support.LdapUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import cn.kuboard.config.LdapProperties;
import lombok.extern.slf4j.Slf4j;

/**
 * 解析用户所属的组名。
 * <p>
 * 两种来源（用 {@code ldap.group-source} 选择，默认 {@code auto} = 先读属性、属性为空再反查）：
 * <ul>
 *   <li><b>属性</b>：AD 的 {@code memberOf}（值通常是组 DN，取 RDN 作为组名）/ 装了 memberof overlay 的 OpenLDAP；</li>
 *   <li><b>反向查组</b>：{@code (|(member=<userDn>)(uniqueMember=<userDn>))}，适用于本仓库 {@code local-auth}
 *       这类只有 {@code groupOfNames}、没有 {@code memberOf} 的目录。</li>
 * </ul>
 * <p>
 * <b>为什么反向查组要单独一个 {@link LdapTemplate}：</b>
 * {@code spring.ldap.base} 会把 JNDI 上下文直接钉在用户子树（默认 {@code ou=users,dc=...}），
 * 名字只能相对于它解析、不能 {@code ..} 上跳 —— 用主模板传 {@code ou=groups,dc=...} 会被拼成
 * {@code ou=groups,dc=...,ou=users,dc=...} 而报 {@code NameNotFoundException}（已实测）。
 * 所以这里用同一套连接参数另建一个以组子树为根的模板，查询基名留空。
 */
@Slf4j
@Component
public class LdapGroupResolver {

  private static final String PLACEHOLDER = "%s";

  private final LdapProperties props;

  /** 组子树的绝对 DN；为空表示"不反查" */
  private final String groupSearchBase;

  /** 以组子树为根的模板；{@link #groupSearchBase} 为空时为 null */
  private final LdapTemplate groupTemplate;

  public LdapGroupResolver(LdapProperties props, LdapConnectionDetails connectionDetails,
      org.springframework.boot.autoconfigure.ldap.LdapProperties springLdapProperties) {
    this.props = props;
    this.groupSearchBase = resolveGroupSearchBase(props.getGroupSearchBase(), connectionDetails.getBase());
    this.groupTemplate = StringUtils.hasText(this.groupSearchBase)
        ? buildGroupTemplate(connectionDetails, springLdapProperties, this.groupSearchBase)
        : null;
    if (this.groupTemplate == null) {
      log.info("反向查组已关闭（group-search-base 为空，且无法从 spring.ldap.base 推导）");
    } else {
      log.info("反向查组使用 base={}", this.groupSearchBase);
    }
  }

  /** 从用户属性里取组（memberOf 等）；属性为空 / 未配置该属性时返回空列表 */
  public List<String> fromAttributes(Attributes attributes) {
    String attributeName = props.getAttrs().getGroups();
    if (!StringUtils.hasText(attributeName) || attributes == null) {
      return List.of();
    }
    Attribute attribute = attributes.get(attributeName);
    if (attribute == null) {
      return List.of();
    }
    List<String> names = new ArrayList<>();
    try {
      NamingEnumeration<?> values = attribute.getAll();
      while (values.hasMore()) {
        Object value = values.next();
        if (value != null) {
          names.add(toGroupName(value.toString()));
        }
      }
    } catch (NamingException e) {
      log.warn("读取组属性 {} 失败: {}", attributeName, e.getMessage());
    }
    return names;
  }

  /** 反向查组：在组子树下找 member / uniqueMember = 用户 DN 的条目 */
  public List<String> fromReverseSearch(String userDn) {
    if (groupTemplate == null || !StringUtils.hasText(userDn)) {
      return List.of();
    }
    String filter = buildGroupFilter(LdapEncoder.filterEncode(userDn));
    // 变量声明成 AttributesMapper（而不是 lambda 直接传入）以避开 search(LdapQuery, ?) 的重载歧义
    AttributesMapper<String> groupNameMapper = this::toGroupNameFromAttributes;
    try {
      List<String> names = groupTemplate.search(
          LdapQueryBuilder.query().countLimit(props.getMaxResults()).filter(filter), groupNameMapper);
      return names.stream().filter(Objects::nonNull).distinct().toList();
    } catch (DataAccessException | org.springframework.ldap.NamingException e) {
      // 组子树不存在 / 权限不足 / 过滤器属性未定义：都按"没有组"处理，不能让登录失败
      log.warn("反向查组失败（userDn={}）: {}", userDn, e.getMessage());
      return List.of();
    }
  }

  public List<String> resolve(Attributes attributes, String userDn) {
    return switch (props.getGroupSource()) {
      case none -> List.of();
      case attribute -> fromAttributes(attributes);
      case reverse -> fromReverseSearch(userDn);
      case auto -> {
        // 属性有值就用属性：AD 下每个用户少一次搜索（避免 N+1）
        List<String> byAttribute = fromAttributes(attributes);
        yield byAttribute.isEmpty() ? fromReverseSearch(userDn) : byAttribute;
      }
    };
  }

  /**
   * 用用户 DN 填进 {@code group-filter} 模板。占位符个数不强制为 2：
   * AD 只需要 {@code (member=%s)}，写几个 {@code %s} 就填几次，0 个时原样使用（不抛异常）。
   */
  String buildGroupFilter(String encodedDn) {
    String template = props.getGroupFilter();
    if (!StringUtils.hasText(template)) {
      return "(member=" + encodedDn + ")";
    }
    int placeholders = 0;
    int index = template.indexOf(PLACEHOLDER);
    while (index >= 0) {
      placeholders++;
      index = template.indexOf(PLACEHOLDER, index + PLACEHOLDER.length());
    }
    if (placeholders == 0) {
      return template;
    }
    Object[] args = new Object[placeholders];
    Arrays.fill(args, encodedDn);
    return String.format(template, args);
  }

  /** 从组条目里取组名属性（默认 {@code cn}） */
  private String toGroupNameFromAttributes(Attributes attributes) throws NamingException {
    Attribute nameAttribute = attributes.get(props.getGroupNameAttribute());
    return nameAttribute == null ? null : toGroupName(String.valueOf(nameAttribute.get()));
  }

  /** {@code cn=ops,ou=groups,dc=x} -> {@code ops}；不是 DN 时原样返回 */
  String toGroupName(String raw) {
    if (raw == null) {
      return null;
    }
    String value = raw.trim();
    if (!value.contains("=") || !value.contains(",")) {
      return value;
    }
    try {
      LdapName dn = LdapUtils.newLdapName(value);
      for (Rdn rdn : dn.getRdns()) {
        if (rdn.getType().equalsIgnoreCase(props.getGroupNameAttribute())) {
          return String.valueOf(rdn.getValue());
        }
      }
      return String.valueOf(dn.getRdn(dn.size() - 1).getValue());
    } catch (RuntimeException e) {
      // 不是合法 DN（例如组名里带逗号）：按原值返回，比返回 null 更有用
      return value;
    }
  }

  /**
   * 推导 / 规整反向查组的 base：
   * <ol>
   *   <li>显式配置优先；若它不以目录后缀结尾（写的是 {@code ou=Groups} 这类相对值），补上后缀；</li>
   *   <li>未配置时按 {@code ou=users,<suffix>} -> {@code ou=groups,<suffix>} 推导；</li>
   *   <li>推不出来（base 为空 / 只有一级）返回空串 —— 调用方据此关闭反查。</li>
   * </ol>
   */
  static String resolveGroupSearchBase(String configured, String userSearchBase) {
    String suffix = directorySuffix(userSearchBase);
    if (StringUtils.hasText(configured)) {
      String value = configured.trim();
      if (!StringUtils.hasText(suffix)
          || value.toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT))) {
        return value;
      }
      return value + "," + suffix;
    }
    if (!StringUtils.hasText(suffix)) {
      return "";
    }
    try {
      LdapName name = LdapUtils.newLdapName(userSearchBase.trim());
      // LdapName 的索引 0 是最靠近根（字符串最右侧）的 RDN，所以"最左侧"是 size()-1
      Rdn first = name.getRdn(name.size() - 1);
      boolean usersContainer = "ou".equalsIgnoreCase(first.getType())
          && "users".equalsIgnoreCase(String.valueOf(first.getValue()));
      return usersContainer ? "ou=groups," + suffix : "";
    } catch (RuntimeException e) {
      return "";
    }
  }

  /** {@code ou=users,dc=kuboard,dc=cn} -> {@code dc=kuboard,dc=cn}；不足两级返回空串 */
  static String directorySuffix(String base) {
    if (!StringUtils.hasText(base)) {
      return "";
    }
    try {
      LdapName name = LdapUtils.newLdapName(base.trim());
      if (name.size() < 2) {
        return "";
      }
      // 去掉字符串最左侧（最具体）的那一级：LdapName 索引 0 在右侧，所以取 prefix(size-1)
      return name.getPrefix(name.size() - 1).toString();
    } catch (RuntimeException e) {
      return "";
    }
  }

  private static LdapTemplate buildGroupTemplate(LdapConnectionDetails connectionDetails,
      org.springframework.boot.autoconfigure.ldap.LdapProperties springLdapProperties, String base) {
    LdapContextSource source = new LdapContextSource();
    source.setUrls(connectionDetails.getUrls());
    if (StringUtils.hasText(connectionDetails.getUsername())) {
      source.setUserDn(connectionDetails.getUsername());
    }
    if (connectionDetails.getPassword() != null) {
      source.setPassword(connectionDetails.getPassword());
    }
    // 复用 spring.ldap.base-environment 里的 JNDI 超时：目录抖动时反查同样不能挂 30s
    source.setBaseEnvironmentProperties(
        new HashMap<>(springLdapProperties.getBaseEnvironment()));
    source.setBase(base);
    try {
      source.afterPropertiesSet();
      return new LdapTemplate(source);
    } catch (RuntimeException e) {
      log.warn("初始化组检索模板失败，反向查组关闭: {}", e.getMessage());
      return null;
    }
  }
}