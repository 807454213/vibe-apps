# 小句正式服务候选配置 1.8.0-rc5

2026-10-30。后台版本 rc5，新增日账单核对与任务模板，见 [账单说明](TRADE-BILLS.md)。该目录是部署准备材料，尚未在公网运行。Android 已接入会员/订单/退款页面、恢复码及微信 SDK，版本 1.8.0-rc6；合成账号真机恢复与弹窗标志检查见 [设备验证](DEVICE-VERIFICATION.md)。当前没有真实 AppID/商户验收，真实模型、公开启动、付款和新销售开关默认关闭，不能作为已上线收费产品交付。

## 已验证范围

- 生产 ASGI 请求校验、图片真实解码/去元数据、限流及 SQLite 额度事务。
- Caddy 2.11.7 官方 Windows 二进制的生产配置校验通过；下载包 SHA-512 与官方发布校验文件一致。
- 独立本地 Caddy HTTPS → Uvicorn → 虚构模型的真实套接字链路通过，客户端校验证书，三条回复、试用 10→9、重试不重复扣次、伪造代理头覆盖均通过。
- 微信 APIv3 签名、验签、AES-GCM 回调解密、幂等入账、全额退款及订单状态核对使用本机生成的测试密钥验证。没有真实商户下单、付款、退款或模型调用。
- 一致性备份、校验和恢复到新文件测试通过。
- 官方 Docker Compose 5.6.1 Windows 二进制校验后，`config --quiet` 通过，验证了 Compose 配置结构和变量插值。该检查不启动容器。

本机未安装 Docker。容器构建、镜像拉取、Linux 文件权限、ACME 证书、云防火墙和生产持久卷均需在选定服务器上再验证。镜像标签固定，但尚未锁定镜像摘要。不能把本地 TLS 验证当作云部署已完成。

## 服务器准备

建议 Linux x86_64、4GB 内存起步，Docker Engine 和 Compose 插件使用供应商支持版本。[Docker 官方安装说明](https://docs.docker.com/engine/install/ubuntu/)。数据库服务仅单实例、单 worker；本方案没有多机一致性或高可用能力。Dockerfile 选择官方索引列出的 `python:3.12.16-slim-bookworm`，本机测试运行于 Python 3.12.14；容器内需要重新安装依赖并执行相同回归。

公开使用前完成经营主体、模型商用及跨应用书面确认、适用备案/登记、隐私与用户协议及内容治理。完成外部条件和真实模型质量/成本验证后再批准真实模型与公开启动。付款与新销售保持关闭，直到真机、退款、对账及真实商户验收完成；不能用开关替代手续。

部署源代码可置于 `/opt/xiaoju`。只开放 80/443，SSH 限制为管理员来源。API 8000 不映射到主机，数据库不开放端口。域名 A/AAAA 必须只指向实际配置的服务地址；没有 IPv6 服务时不要添加无效 AAAA。

复制 `operator.env.example` 为 `operator.env`，填写 `PUBLIC_DOMAIN`（例如 api.xiaojureply.com）、`REPLY_PUBLIC_URL`（对应 HTTPS origin）和实际 `REPLY_SECRET_DIR`。名称仅示例，不表示域名已注册。文件权限设为 600，内容不要包含模型或支付密钥。

## 密钥权限

独立于源码创建 `/opt/xiaoju-private`。通过主机 Python 运行 `service/ops.py init-secrets --directory /opt/xiaoju-private`，已存在文件会拒绝覆盖。该命令只创建代理和 IP 摘要密钥，不会生成模型密钥。模型密钥由运营者通过服务器上的安全输入方式写入 `ark_api_key`，不得写入聊天、源码、命令参数或 APK。

Linux root 管理员完成以下权限设置。先确认目录及三个文件是真实文件、不含符号链接，且路径为自己的部署密钥目录：

```bash
chown root:root /opt/xiaoju-private
chmod 700 /opt/xiaoju-private
chown root:root /opt/xiaoju-private/proxy_secret
chmod 644 /opt/xiaoju-private/proxy_secret
chown 10001:10001 /opt/xiaoju-private/ip_secret /opt/xiaoju-private/ark_api_key
chmod 600 /opt/xiaoju-private/ip_secret /opt/xiaoju-private/ark_api_key
```

代理密钥需要 API 和 Caddy 两个容器读取，文件 644 放在 root 专用的 700 父目录中；主机其他普通用户无法遍历该目录，容器只读挂载指定文件。其他密钥仅 API 的 UID 10001 可读。不要把整个密钥目录挂入 Caddy，也不要把主机 Docker 管理权限授予普通账号。Compose 的文件型 secrets 不保证为主机文件重新设置 uid/mode，因此这里明确设置主机文件权限。

## 部署与核验

以下命令均在 `deploy` 目录执行，显式指定 env 文件同时供 Compose 插值和容器使用：

```bash
docker compose --env-file operator.env config --quiet
docker compose --env-file operator.env build --pull api
docker compose --env-file operator.env run --rm --no-deps --entrypoint python api -c "from pathlib import Path; assert all(Path('/run/secrets/'+n).read_bytes().strip() for n in ('proxy_secret','ip_secret','ark_api_key')); print('API secret files readable; values hidden')"
docker compose --env-file operator.env run --rm --no-deps --entrypoint sh caddy -c 'test -r /run/secrets/proxy_secret && echo "Caddy secret readable; value hidden"'
docker compose --env-file operator.env up -d
docker compose --env-file operator.env ps
```

默认未批准公开启动，API 应拒绝启动；这不是通过调整健康检查绕过的问题。条件完成后再设置真实启动开关。对外 `/health` 必须返回生产版本和 `mode=ark`，不应消耗一次模型额度。再用运营者专用测试账号/非真实聊天图片验证试用、登录、成功计次、失败返还、断网重试和删除。支付关闭时商品列表为空，不应出现可购买承诺。

Caddy 应自动取得公开证书，客户端验证域名与证书链。关闭 80/443 或域名/备案未就绪时，不应将其判为应用已上线。检查重启后数据库余额保持，确保 API 8000 无公网入口。不要在日志中输出请求正文、令牌、截图或密钥。监控至少包含 HTTPS 可达、证书到期、数据库空间、错误率、余额预算与备份成功；当前只提供本地存活/就绪能力，没有外部告警服务。

## 备份与恢复

在线备份使用 SQLite backup API，不能直接复制正在写入的单个数据库文件忽略 WAL。可在 API 容器执行：

```bash
docker compose --env-file operator.env exec api python -m service.ops backup --database /var/lib/xiaoju/service.sqlite3 --destination /var/lib/xiaoju/backups
```

输出仅为清单路径。把对应 `.sqlite3` 和 `.manifest.json` 作为一组复制到加密的异机备份位置；同一持久卷内的副本不能防止整机/磁盘故障。备份中有账号摘要及财务元数据，按敏感运营资料管理，不进入源码或发布包。

在独立位置执行 `python service/ops.py verify <manifest>`，再执行 `restore-new <manifest> --target <新的数据库路径>`。恢复拒绝覆盖现有文件。先停止应用、保留旧卷与旧版本，再在新目录/新卷验证恢复，切换服务后检查账号余额与订单，避免丢失切换后产生的新订单。不要执行 `docker compose down -v`。当前没有自动异机备份与保留期任务，需在真实服务器配置并演练。

## 支付接入尚需完成

现有后端仅为候选实现：固定微信域名、商户签名、平台公钥验签、通知验签后解密、服务端价格快照、服务端查单、唯一交易号和原子入账。客户端支付返回值不具有授予会员的权限。月度为一次购买 30 天，手动续费，不是自动扣款协议。

后台已补全额退款、退款通知、状态定期核对和可选支付密钥挂载；手机端已接入微信 SDK 与会员/订单/退款/恢复页面。仍需真机验收、真实 AppID/签名绑定、商户及 APP 支付权限、日账单对账、外部退款修复和客服。默认额度 300 次只是待评估配置；售价未设定，测试金额不是销售价格。

具体退款状态、运营审核命令、可选 Compose 覆盖和周期任务说明见 [退款与订单核对](PAYMENTS-OPERATIONS.md)。

## 数据说明需要与 App 同步

后台新保留删除前安装凭证摘要 90 天，防止同凭证注销后重复领取试用，不含设备硬件标识；另保留不含账号的每日注册汇总。支付开启后会保留最少订单/交易元数据，注销账号清除关联账号但不会抹去法定应保留的财务记录，具体保留期限需根据实际义务确定。目前尚未向真实用户开放新增处理，Android 的正式隐私说明、再次同意和删除说明必须在发布前同步。
