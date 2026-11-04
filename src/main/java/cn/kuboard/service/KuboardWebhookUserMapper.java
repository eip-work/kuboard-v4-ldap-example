package cn.kuboard.service;

import java.util.List;

import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;

import org.springframework.ldap.core.ContextMapper;
import org.springframework.ldap.core.DirContextAdapter;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import cn.kuboard.config.LdapProperties;
import cn.kuboard.util.GeneralizedTime;
import cn.kuboard.webhook.user.KuboardWebhookUser;
import lombok.RequiredArgsConstructor;

/**
 * LDAP 条目 -> Kuboard 用户模型。
 * <p>
 * 用 {@link ContextMapper} 而不是 {@code AttributesMapper}：反向查组需要用户条目的 <b>DN</b>
 * （{@code (member=uid=user01,ou=users,...)}），属性映射器拿不到 DN。
 * <p>
 * 属性名全部来自 {@code ldap.attrs.*}，组由 {@link LdapGroupResolver} 决定（属性 / 反查 / 关闭）。
 * 组为空时置 {@code null} 而不是空数组：Jackson 的 {@code NON_NULL} 会省略该字段，
 * Kuboard 侧等价于"没有外部组"。
 */
@Component
@RequiredArgsConstructor
public class KuboardWebhookUserMapper implements ContextMapper<KuboardWebhookUser> {

  private final LdapProperties props;

  private final LdapGroupResolver groupResolver;

  @Override
  public KuboardWebhookUser mapFromContext(Object ctx) throws NamingException {
    DirContextAdapter adapter = (DirContextAdapter) ctx;
    Attributes attributes = adapter.getAttributes();
    LdapProperties.Attrs attrs = props.getAttrs();

    KuboardWebhookUser user = new KuboardWebhookUser();
    user.setUsername(firstValue(attributes, attrs.getUsername()));
    user.setFullName(firstValue(attributes, attrs.getFullName()));
    user.setEmail(firstValue(attributes, attrs.getEmail()));
    user.setCreateTime(GeneralizedTime.parse(firstValue(attributes, attrs.getCreateTime())));

    List<String> groups = groupResolver.resolve(attributes, adapter.getNameInNamespace());
    user.setGroups(groups.isEmpty() ? null : groups);
    return user;
  }

  private static String firstValue(Attributes attributes, String name) throws NamingException {
    if (!StringUtils.hasText(name)) {
      return null;
    }
    Attribute attribute = attributes.get(name);
    if (attribute == null || attribute.size() == 0) {
      return null;
    }
    Object value = attribute.get();
    return value == null ? null : value.toString();
  }
}