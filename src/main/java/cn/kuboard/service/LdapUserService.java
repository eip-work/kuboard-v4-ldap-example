package cn.kuboard.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.ldap.core.LdapTemplate;
import org.springframework.ldap.query.LdapQuery;
import org.springframework.ldap.query.LdapQueryBuilder;
import org.springframework.ldap.support.LdapEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import cn.kuboard.config.LdapProperties;
import cn.kuboard.webhook.common.KuboardWebhookPage;
import cn.kuboard.webhook.user.KuboardWebhookUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * LDAP 查询的唯一入口。
 * <p>
 * 所有落到过滤器里的调用方输入都必须先过 {@link LdapEncoder#filterEncode}：
 * 它转义 {@code \ * ( ) NUL} —— 正是 LDAP 过滤器注入的入口字符。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LdapUserService {

  private final LdapTemplate ldapTemplate;
  private final KuboardWebhookUserMapper userMapper;
  private final LdapProperties props;

  /**
   * 校验用户名 / 密码。
   *
   * @throws EmptyResultDataAccessException 用户不存在
   * @throws org.springframework.ldap.AuthenticationException 密码错误
   * @throws org.springframework.dao.DataAccessException 结果集异常（如命中多条）
   * @throws org.springframework.ldap.NamingException 目录故障（不可达 / 超时 / 协议错误）
   */
  public void authenticate(String username, String password) {
    LdapQuery query = LdapQueryBuilder.query().filter(exactFilter(username));
    ldapTemplate.authenticate(query, password);
  }

  /**
   * 按用户名精确查询用户；找不到抛 {@link EmptyResultDataAccessException}。
   * <p>
   * 用属性检索而不是拼 DN：DN 的 RDN 在不同目录里可能是 {@code uid} / {@code cn} / {@code sAMAccountName}，
   * 拼 DN 的写法在 AD 上一律失败（基线 E1）。
   */
  public KuboardWebhookUser findByUsername(String username) {
    LdapQuery query = LdapQueryBuilder.query()
        .countLimit(2)
        .attributes(returningAttributes())
        .filter(exactFilter(username));
    return ldapTemplate.search(query, userMapper).stream()
        .filter(u -> username.equals(u.getUsername()))
        .findFirst()
        .orElseThrow(() -> new EmptyResultDataAccessException(1));
  }

  /**
   * 用户列表（支持模糊搜索 + 分页）。
   * <p>
   * 分页在内存里做：LDAP 的 paged results 要求多次调用复用同一条连接
   * （Spring LDAP 的 {@code PagedResultsDirContextProcessor} 明确要求 SingleContextSource 或事务），
   * 对"样例"来说代价大于收益；这里改为一次取回（受 {@code max-results} 上限保护）后切片。
   */
  public KuboardWebhookPage<KuboardWebhookUser> list(int pageNum, int pageSize, String search) {
    int page = Math.max(pageNum, 1);
    int size = Math.min(Math.max(pageSize, 1), Math.max(props.getMaxPageSize(), 1));

    List<KuboardWebhookUser> all = search(search);

    long offset = (long) (page - 1) * size;
    int from = (int) Math.min(offset, all.size());
    int to = Math.min(from + size, all.size());

    KuboardWebhookPage<KuboardWebhookUser> result =
        new KuboardWebhookPage<>(page, size, all.size(), new ArrayList<>(all.subList(from, to)));
    log.debug("list users: page={}, size={}, search={}, total={}", page, size, search, all.size());
    return result;
  }

  /**
   * 模糊搜索；结果中精确命中排第一 —— Kuboard 的 {@code findByUsername} 走 list 端点并取 {@code list[0]}，
   * 否则 user01 与 user010 并存时会取错人（进而取错 groups，最终影响授权，基线 E8）。
   */
  public List<KuboardWebhookUser> search(String search) {
    String term = StringUtils.hasText(search) ? search.trim() : "";
    String filter = term.isEmpty()
        ? props.getListAllFilter()
        : String.format(props.getUserSearchFilter(), LdapEncoder.filterEncode(term));

    LdapQuery query = LdapQueryBuilder.query()
        .countLimit(props.getMaxResults())
        .attributes(returningAttributes())
        .filter(filter);
    List<KuboardWebhookUser> users = ldapTemplate.search(query, userMapper);
    if (users.size() >= props.getMaxResults()) {
      log.warn("search result reached max-results={}, 结果可能被截断（term={}）", props.getMaxResults(), term);
    }
    if (!term.isEmpty()) {
      users.sort(Comparator.comparing((KuboardWebhookUser u) -> !term.equals(u.getUsername())));
    }
    return users;
  }

  private String exactFilter(String username) {
    return String.format(props.getUserFilter(), LdapEncoder.filterEncode(username));
  }

  /**
   * 用户条目要取回的属性：{@code *} = 全部普通属性，外加创建时间属性。
   * <p>
   * {@code createTimestamp} 是 OpenLDAP 的<b>操作属性</b>（RFC 4512 的 OPERATIONAL），
   * 默认不随普通搜索返回 —— 不显式点名就永远拿不到，{@code createTime} 会一直是 null（实测：
   * local-auth 的目录里条目确实有 {@code createTimestamp}，但响应里没有该字段）。
   * AD 的 {@code whenCreated} 是普通属性，重复点名也无害。
   */
  private String[] returningAttributes() {
    String createTime = props.getAttrs().getCreateTime();
    return StringUtils.hasText(createTime)
        ? new String[] {"*", createTime.trim()}
        : new String[] {"*"};
  }
}