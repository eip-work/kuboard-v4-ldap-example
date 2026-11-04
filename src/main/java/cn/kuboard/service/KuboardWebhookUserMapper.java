package cn.kuboard.service;

import java.util.ArrayList;
import java.util.List;

import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;

import org.springframework.ldap.core.AttributesMapper;
import org.springframework.stereotype.Component;

import cn.kuboard.webhook.user.KuboardWebhookUser;

/**
 * LDAP 属性 -> Kuboard 用户模型。
 * <p>
 * B2 只把原控制器里的内部类搬出来并修掉空指针：属性名与"示例用的硬编码分组"保持原样，
 * 到 B3 再改成可配置属性名 + 真正读目录（memberOf / 反向查组）。
 */
@Component
public class KuboardWebhookUserMapper implements AttributesMapper<KuboardWebhookUser> {

  @Override
  public KuboardWebhookUser mapFromAttributes(Attributes attributes) throws NamingException {
    KuboardWebhookUser user = new KuboardWebhookUser();
    user.setUsername(firstValue(attributes, "uid"));
    user.setFullName(firstValue(attributes, "cn"));
    // email / createTime 仍留空：B3 才从目录映射

    // FIXME(B3): 这里仍是从示例沿袭的硬编码分组，B3 改为读 memberOf 或反向查组
    String username = user.getUsername() == null ? "" : user.getUsername();
    List<String> groups = new ArrayList<>();
    groups.add("test-group");
    if (username.endsWith("1")) {
      groups.add("group1");
    }
    if (username.endsWith("2")) {
      groups.add("group2");
    }
    user.setGroups(groups);
    return user;
  }

  private static String firstValue(Attributes attributes, String name) throws NamingException {
    Attribute attribute = attributes.get(name);
    if (attribute == null || attribute.size() == 0) {
      return null;
    }
    Object value = attribute.get();
    return value == null ? null : value.toString();
  }
}