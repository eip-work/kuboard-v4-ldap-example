# Kuboard v4 · LDAP Webhook 样例（中文）

本仓库是 Kuboard v4「**外部用户库（Webhook）**」的参考实现：把 Kuboard 的 3 个 webhook 端点翻译成
LDAP 查询，让 LDAP / AD 账号用原有密码登录 Kuboard。Kuboard 本体见 <https://github.com/eip-work/kuboard>。

> 完整的中文流程（界面路径、字段映射、常见问题、安全建议）由官网维护，避免两处文档漂移：
> **<https://kuboard.cn/v4/user/ldap-webhook.html>**
> 英文说明见 [README.md](./README.md)。

## 30 秒跑通

```bash
git clone https://github.com/eip-work/kuboard-v4-ldap-example.git
cd kuboard-v4-ldap-example
cp .env.example .env        # 可选：改端口 / 口令 / 镜像地址
docker compose up -d
```

1. 打开 <http://localhost:8000>，用 `admin` / `Kuboard123`（内建用户库）登录。
2. **系统管理 → 设置 → 系统设置 → 用户登录设置 → 外部用户库**：
   打开「启用外部用户 Webhook」，填 `http://ldap-example:9090/api/kuboard/example/ldap-users`，保存。
   地址必须从 **Kuboard 服务端**可达，不要填 `localhost`。
3. 退出登录，在登录页「**用户来源**」选「**Webhook 用户库**」，用 `user01` / `password1` 登录。
4. 授权：**系统管理 → 用户与权限 → 用户**（来源切到 Webhook 用户库）→ 关联用户组。
   样例用户都在 `test-group` 组里（组名需在 Kuboard 中存在同名用户组并已绑定角色）。

样例目录中的账号：

| 用户名 | 密码 | 所属组 |
| --- | --- | --- |
| `user01` | `password1` | `test-group` |
| `user02` | `password2` | `test-group` |

## 协议速查

| 方法 | 路径 | 用途 |
| --- | --- | --- |
| `POST` | `{base}` | 认证（登录） |
| `GET` | `{base}?pageNum=&pageSize=&username=` | 用户列表 / 搜索 |
| `GET` | `{base}/{username}` | 查询单个用户 |

列表命中数达到 `LDAP_MAX_RESULTS`（默认 1000）时响应带 `X-Kuboard-Truncated: true`
（此时 `total` 只是下界，不是真实总数；Kuboard 只读 body，不受影响）。

返回码：`0` 成功、`1` 认证失败（含用户不存在，避免账号枚举）、`2` 用户未找到（仅单个用户查询）、
`3` 服务端错误。业务结果一律 HTTP 200 + `code`；配置了 HMAC 共享密钥时，验签失败返回 HTTP 401。

## 接入自己的目录

所有连接参数、过滤器、属性映射都是环境变量（`LDAP_*` / `LDAP_ATTR_*`），改配置即可，无需改代码。
「切到 AD」的完整对照表、过滤器写法（`%s` 不是 `{0}`、含 `&|()*` 的值必须加引号）以及排查步骤见
[README.md 的 Connect your own directory](./README.md#connect-your-own-directory) 与官网文档。

## 发布

```bash
git tag v4.3.6.0 && git push origin v4.3.6.0
```

CI 会构建 **linux/amd64 + linux/arm64** 双架构镜像（Docker Hub 为规范源，同时推 GHCR），
并用刚发布的同一份镜像依次校验：`revision` label 与 commit 一致
（`scripts/assert-image-revision.sh`）、架构清单含双平台（`scripts/assert-multiarch.sh`，
buildx 漏写 `platforms` 时会静默丢 arm64）、`smoke-test.sh`、`kuboard-contract.sh`。

## 自检

```bash
# 协议冒烟（认证 / 注入 / 单个用户 / 分页 / 信息泄露）
BASE_URL=http://localhost:18080 bash scripts/smoke-test.sh    # 期望 SMOKE TEST PASSED

# Kuboard 契约仿真（HMAC 原始字节签名 / 响应签名 / ?username= 取 list[0] / 错误码 / 严格 JSON）
BASE_URL=http://localhost:18080 bash scripts/kuboard-contract.sh   # 期望 CONTRACT TEST PASSED

# 单元 + 协议测试（内嵌 LDAP，不需要 Docker）
mvn -B clean verify
```

## 发布镜像

打 tag 即发布（`git tag v4.3.6.0 && git push origin v4.3.6.0`）：CI 构建**一次**镜像，
同时推两个仓库并跑门禁（`smoke-test.sh` + `kuboard-contract.sh`，且校验镜像的
`org.opencontainers.image.revision` 等于本次 commit）：

| 仓库 | 镜像 | 角色 |
| --- | --- | --- |
| Docker Hub | `eipwork/kuboard-v4-ldap-example` | **规范源**（compose / `.env.example` / 集成环境都拉它） |
| GHCR | `ghcr.io/eip-work/kuboard-v4-ldap-example` | 备用源（公开包免费） |

发布需要仓库 secrets `DOCKERHUB_USERNAME` / `DOCKERHUB_TOKEN`（Docker Hub Access Token，
需对 `eipwork/kuboard-v4-ldap-example` 有写权限）；缺失时发布 job **直接失败**，
不会只推 GHCR 造成「文档指向的 `:v4` 没人更新」。

## 许可

Apache-2.0，见 [LICENSE](./LICENSE)。