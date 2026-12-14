# 看看检测 · 单家庭统计服务

手机安排检测并直接访问获准使用的视频源。服务器只保存试播指标，不转发直播、不控制手机。适合一台家庭节点。不要把不同家庭或运营商的样本混入同一个数据库。

## 甲骨文云部署包

本项目计划使用 Cloudflare 托管的 node.example.org，手机与 KANKAN_HOME_URL 统一填写 https://node.example.org。仅为新域名配置解析和 HTTPS，保留 kan.example.org 的 EdgeOne Pages 记录及验证记录。

适用已配置 systemd 与 HTTPS 反向代理的 Linux 主机。程序使用 Python 3.10+、SQLite 3.24+ 和 Gunicorn。数据库单独保存在 /var/lib/kankan/quality.sqlite。无需公网开放 SQLite 或 18761。

1. 选择专用 HTTPS 子域名，核实 DNS、证书和代理服务。检查本机回环端口 18761 是否空闲，如已有占用，同时调整两个配置样例。保留现有站点、证书与代理配置的可恢复副本。
2. 将服务包解压到 /opt/kankan，目录及代码由管理员持有，服务账户只需读权限。执行 `python3 -m venv /opt/kankan/venv` 及 `/opt/kankan/venv/bin/pip install gunicorn`。
3. 通过受控渠道准备独立的随机读写令牌。各用 32 字节随机数据编码为 URL 安全的 Base64。将 KANKAN_HOME_WRITE_TOKEN 和 KANKAN_HOME_READ_TOKEN 以每行一条 KEY=VALUE 存入 /etc/kankan/home.env，文件仅 root 可读。不要复用已有腾讯云测活令牌。
4. 检查 deploy/kankan.service 后安装到 /etc/systemd/system/，执行 `systemctl daemon-reload` 和 `systemctl enable --now kankan.service`。如已有 Nginx，只在新域名对应的 HTTPS server 块内引用 deploy/nginx-location.conf。配置检查通过后按原运维方式重载。其他代理需保持请求体、鉴权头和路径，不缓存报表或记录请求内容。
5. 手机安装 1.1.0 后在“同步设置”填写 HTTPS 根地址及写入令牌。完成授权试播后点“立即同步”。浏览器打开同一地址，输入只读令牌核对报告。重复同步应显示新增 0 条。服务不内置任何凭据。
6. 需要影响河南订阅时，将配套脚本、工作流同步至目标仓库。在 GitHub Actions 仓库 Secrets 配置 KANKAN_HOME_URL 和 KANKAN_HOME_READ_TOKEN。只填根地址和只读令牌。没有配置或服务不可用时继续原有规则。
7. 回滚时关闭手机同步，移除新增的两个 Actions 配置，撤下新域名的代理配置并停止此服务。保留 SQLite 文件。若要备份运行中的数据库，使用 SQLite 在线备份功能。

## 数据与限制

- POST /v1/report 使用写入令牌。一次最多 2,000 条，512 KiB。仅接收 id、time、ok、firstMs、width、height。手机每次发送当前列表最近七天每个地址的最新样本。断线多轮时，同一地址的早期结果可能被新样本覆盖。
- GET /v1/quality 使用独立只读令牌。服务按地址摘要和毫秒时间去重、按七天滚动统计，返回最近的 2,000 个地址。过期数据在下次写入时清理，停止写入后仍可能留在磁盘。
- 地址摘要可与已知列表匹配，不是匿名凭据。服务或其反向代理可见网络出口 IP。仅在同意将试播指标发往所选主机后开启。没有原始播放 URL、SSID、频道名、设备序列号或视频文件。
- 本地运行 `python -B server/test_quality.py -v` 需 Python、OpenSSL 和 Node.js 22+，测试通过临时回环 HTTPS 服务及虚构 URL 验证读写与排序。Windows 可设置 OPENSSL、OPENSSL_CONF 及 KANKAN_TEST_KEYS 指定测试工具和临时证书目录。

## 1.2 社区投稿与省份识别

- GET /v1/region 根据 Cloudflare 转发的出口地址查询本地地区表，仅返回省份代码和运营商估计。没有匹配则尝试区域头或返回未知。接口不接收 GPS 坐标。地区预测会受出口路由影响，需用户核对。
- POST /v1/community 不需登录，接收 profile、region、carrier、samples。每条记录只允许 6 个质量字段，限制 512 KiB 和每批 2,000 条，同一分组按地址摘要和采样时间去重。每分钟每来源最多 8 次、全服务 120 次。单个 worker 在内存中用每分钟更换的盐计算来源摘要，社区表最多 20 万行。Cloudflare 入口部署时，源站仅允许受信任的隧道连接，禁止公网直接向源站提供转发头。
- GET /v1/community 要求报表只读令牌，仅返回近七天分组汇总。投稿未经设备认证，不提供用户或设备去重，不驱动家庭订阅排序。家庭写入与读取接口继续使用原有独立凭据。
- 地区数据来自 [ip2region](https://github.com/lionsoul2014/ip2region/tree/90ffc814a235c539d554a55fa01593769cbecf1f)。运行 `python -B server/region_db.py <缓存目录> <产物目录> --download` 构建省级数据，将 regions.bin 和上游 LICENSE.md 与 region_db.py 一同部署。源文件哈希固定，服务运行时不向第三方发送地址。地区表缺失不会阻断家庭服务。
- 当采用现有 Cloudflare Tunnel 时，保留隧道和回环服务，无需配置新公网端口或变更其他站点。

## 1.3 HTTP 链接检测

手机继续使用家庭和社区各自的接口。新版 POST 的顶层字段 metric 为 http，单条结果只能包含 id、time、ok、status、responseMs。只有 200 和 206 标记为可达。未收到 HTTP 状态时 status 为 0。服务器按来源和指标分表，旧版试播结果不作为 HTTP 样本。

只读请求使用 /v1/quality?metric=http 或 /v1/community?metric=http。无参数请求保留历史试播语义。网页版默认显示 HTTP 结果，可切换到旧版记录。河南列表优先使用家庭节点的链接检测结果。在没有任何有效 HTTP 样本时才回退到历史试播数据，社区投稿不参与家庭排序。

先更新服务并保留原数据库和配置，再使用 1.3 客户端上传。1.2 服务不接受新增指标。
