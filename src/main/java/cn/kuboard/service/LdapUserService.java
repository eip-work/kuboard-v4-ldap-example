package cn.kuboard.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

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
 * <p>
 * <b>用户名比较一律大小写无关</b>：LDAP 的 {@code uid} / {@code sAMAccountName} 等属性在
 * schema 里用的是 {@code caseIgnoreMatch}（等值匹配本身就忽略大小写），因此服务层的内存过滤
 * 与"精确命中优先"排序也必须忽略大小写——否则会出现「认证通过（LDAP 忽略了大小写），
 * 但查询查不到（应用层用 equals 卡了大小写）」的分裂，Kuboard 侧表现为「能登录、拿不到
 * fullName/email/groups」→ 授权为空。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LdapUserService {

  private final LdapTemplate ldapTemplate;
  private final KuboardWebhookUserMapper userMapper;
  private final LdapProperties props;

  /**
   * 一次搜索结果：{@code truncated=true} 表示命中数达到 {@code ldap.max-results} 上限，
   * 列表可能被截断（此时 {@code total} 也只是一个下界，不是真实总数）。
   */
  public record SearchResult(List<KuboardWebhookUser> users, boolean truncated) {
  }

  /** 分页结果 + 截断标记（{@code truncated} 透出为响应头 {@code X-Kuboard-Truncated}）。 */
  public record ListResult(KuboardWebhookPage<KuboardWebhookUser> page, boolean truncated) {
  }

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
   * <p>
   * 后置过滤用 {@link String#equalsIgnoreCase}：LDAP 的等值匹配本身忽略大小写，内存里再用
   * 大小写敏感的 {@code equals} 会把「认证成功」的用户判成「不存在」。
   */
  public KuboardWebhookUser findByUsername(String username) {
    LdapQuery query = LdapQueryBuilder.query()
        .countLimit(2)
        .attributes(returningAttributes())
        .filter(exactFilter(username));
    return ldapTemplate.search(query, userMapper).stream()
        .filter(u -> u != null && username.equalsIgnoreCase(u.getUsername()))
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
  public ListResult list(int pageNum, int pageSize, String search) {
    int page = Math.max(pageNum, 1);
    int size = Math.min(Math.max(pageSize, 1), Math.max(props.getMaxPageSize(), 1));

    SearchResult result = searchWithMeta(search);
    List<KuboardWebhookUser> all = result.users();

    long offset = (long) (page - 1) * size;
    int from = (int) Math.min(offset, all.size());
    int to = Math.min(from + size, all.size());

    KuboardWebhookPage<KuboardWebhookUser> pageResult =
        new KuboardWebhookPage<>(page, size, all.size(), new ArrayList<>(all.subList(from, to)));
    log.debug("list users: page={}, size={}, search={}, total={}, truncated={}",
        page, size, search, all.size(), result.truncated());
    return new ListResult(pageResult, result.truncated());
  }

  /**
   * 模糊搜索；结果中精确命中排第一 —— Kuboard 的 {@code findByUsername} 走 list 端点并取
   * {@code list[0]}，否则 user01 与 user010 并存时会取错人（进而取错 groups，最终影响授权，基线 E8）。
   * <p>
   * "精确命中"比较用 {@code equalsIgnoreCase}：目录里的 {@code uid} 可能大小写与输入不同。
   */
  public List<KuboardWebhookUser> search(String search) {
    return searchWithMeta(search).users();
  }

  /**
   * 同 {@link #search(String)}，但额外返回 {@code truncated}：
   * 命中数达到 {@code ldap.max-results} 时置 true（响应侧透出为 {@code X-Kuboard-Truncated} 头）。
   */
  public SearchResult searchWithMeta(String search) {
    String term = StringUtils.hasText(search) ? search.trim() : "";
    String filter = term.isEmpty()
        ? props.getListAllFilter()
        : String.format(props.getUserSearchFilter(), LdapEncoder.filterEncode(term));

    int maxResults = Math.max(props.getMaxResults(), 1);
    LdapQuery query = LdapQueryBuilder.query()
        .countLimit(maxResults)
        .attributes(returningAttributes())
        .filter(filter);
    List<KuboardWebhookUser> users = ldapTemplate.search(query, userMapper);

    // JNDI 在到达 countLimit 时是静默截断（不抛 SizeLimitExceeded），因此只能按"是否顶到上限"判断。
    // 命中数恰好等于上限时会误报一次：宁可多报（可观测），也不要漏报（用户永久不可见）。
    boolean truncated = users.size() >= maxResults;
    if (truncated) {
      log.warn("search result reached max-results={}, 结果被截断（term={}）", maxResults, term);
    }
    if (!term.isEmpty()) {
      users.sort(Comparator.comparing(
          (KuboardWebhookUser u) -> !term.equalsIgnoreCase(u.getUsername())));
    }
    return new SearchResult(users, truncated);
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
