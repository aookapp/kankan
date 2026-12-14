# 可选的检测报告服务

播放器可独立运行。本服务供自行部署的版本接收 HTTP 检测结果、返回粗略网络地区和显示汇总报告。家庭报告和社区投稿分开保存，服务器不转发直播。

## 容器与迁移

[容器部署](deploy/README.md)包含正式服务和无数据待命服务两种配置。使用同一份不可变镜像，数据库和授权文件留在运行环境。主节点独占写入。更换主机前，确认最近一次[加密快照能在本机恢复](deploy/SYNC.md)，停写并取得最后一份一致快照后再切换，不要把两个独立的 SQLite 库同时接入生产流量。

节目单与播放列表可以通过[单独的内容处理容器](../deploy/content/README.md)生成。该容器不需要质量库、入口凭据或应用签名密钥。

## 自行部署

只有自行运营这些服务时才需要配置。使用自己的 HTTPS 根地址，并在构建配置中写明真实的服务所在地。不要把地址、用户样本、数据库和凭据提交到源码仓库。

适用已配置 systemd 与 HTTPS 反向代理的 Linux 主机。程序使用 Python 3.10+、SQLite 3.24+ 和 Gunicorn。数据库单独保存在 /var/lib/kankan/quality.sqlite。无需公网开放 SQLite 或 18761。

1. 选择专用 HTTPS 子域名，核实 DNS、证书和代理服务。检查本机回环端口 18761 是否空闲，如已有占用，同时调整两个配置样例。保留现有站点、证书与代理配置的可恢复副本。
2. 将服务包解压到 /opt/kankan，目录及代码由管理员持有，服务账户只需读权限。执行 `python3 -m venv /opt/kankan/venv` 及 `/opt/kankan/venv/bin/pip install gunicorn`。
3. 通过受控渠道准备独立的随机读写令牌。各用 32 字节随机数据编码为 URL 安全的 Base64。将 KANKAN_HOME_WRITE_TOKEN 和 KANKAN_HOME_READ_TOKEN 以每行一条 KEY=VALUE 存入 /etc/kankan/home.env，文件仅 root 可读。不要复用已有腾讯云测活令牌。
4. 检查 deploy/kankan.service 后安装到 /etc/systemd/system/，执行 `systemctl daemon-reload` 和 `systemctl enable --now kankan.service`。如已有 Nginx，只在新域名对应的 HTTPS server 块内引用 deploy/nginx-location.conf。配置检查通过后按原运维方式重载。其他代理需保持请求体、鉴权头和路径，不缓存报表或记录请求内容。
5. 在配置了服务的自用版中，先选择本机测速，再到检测设置中单独启用家庭模式。浏览器访问服务主页，输入只读令牌核对报告。服务不内置凭据。
6. 若要参与生成列表时的排序，在自己的配置里给相应分组启用 `ranking` 的 `home` 选项。仅在运行生成器的环境中设置 `KANKAN_HOME_URL` 和 `KANKAN_HOME_READ_TOKEN`。读写令牌分开保管。
7. 停用时先关闭设备上的同步选项，再撤下代理配置和服务。保留数据库备份。运行中的 SQLite 使用在线备份功能。

## 数据与限制

- POST /v1/report 使用写入令牌。一次最多 2,000 条，512 KiB。仅接收 id、time、ok、firstMs、width、height。手机每次发送当前列表最近七天每个地址的最新样本。断线多轮时，同一地址的早期结果可能被新样本覆盖。
- GET /v1/quality 使用独立只读令牌。服务按地址摘要和毫秒时间去重、按七天滚动统计，返回最近的 2,000 个地址。过期数据在下次写入时清理，停止写入后仍可能留在磁盘。
- 地址摘要可与已知列表匹配，不是匿名凭据。服务或其反向代理可见网络出口 IP。仅在同意将试播指标发往所选主机后开启。没有原始播放 URL、SSID、频道名、设备序列号或视频文件。
- 本地运行 `python -B server/test_quality.py -v` 需 Python、OpenSSL 和 Node.js 22+，测试通过临时回环 HTTPS 服务及虚构 URL 验证读写与排序。Windows 可设置 OPENSSL、OPENSSL_CONF 及 KANKAN_TEST_KEYS 指定测试工具和临时证书目录。

## 社区投稿与省份识别

- GET /v1/region 根据 Cloudflare 转发的出口地址查询本地地区表，仅返回省份代码和运营商估计。没有匹配则尝试区域头或返回未知。接口不接收 GPS 坐标。地区预测会受出口路由影响，需用户核对。
- POST /v1/community 不需登录，接收 profile、region、carrier、samples。每条记录只允许 6 个质量字段，限制 512 KiB 和每批 2,000 条，同一分组按地址摘要和采样时间去重。每分钟每来源最多 8 次、全服务 120 次。单个 worker 在内存中用每分钟更换的盐计算来源摘要，社区表最多 20 万行。Cloudflare 入口部署时，源站仅允许受信任的隧道连接，禁止公网直接向源站提供转发头。
- GET /v1/community 要求报表只读令牌，仅返回近七天分组汇总。投稿未经设备认证，不提供用户或设备去重，不驱动家庭订阅排序。家庭写入与读取接口继续使用原有独立凭据。
- 地区数据来自 [ip2region](https://github.com/lionsoul2014/ip2region/tree/90ffc814a235c539d554a55fa01593769cbecf1f)。运行 `python -B server/region_db.py <缓存目录> <产物目录> --download` 构建省级数据，将 regions.bin 和上游 LICENSE.md 与 region_db.py 一同部署。源文件哈希固定，服务运行时不向第三方发送地址。地区表缺失不会阻断家庭服务。
- 当采用现有 Cloudflare Tunnel 时，保留隧道和回环服务，无需配置新公网端口或变更其他站点。

## HTTP 链接检测

安卓 1.9.5 起，开启共享的客户端只向 /v1/community 提交质量记录。原有家庭接口继续供其他专用节点使用。新版 POST 的顶层字段 metric 为 http，单条结果只能包含 id、time、ok、status、responseMs。只有 200 和 206 标记为可达。未收到 HTTP 状态时 status 为 0。服务器按来源和指标分表，旧版试播结果不作为 HTTP 样本。

只读请求使用 /v1/quality?metric=http 或 /v1/community?metric=http。无参数请求保留历史试播语义。网页版默认显示 HTTP 结果，可切换到旧版记录。河南列表优先使用家庭节点的链接检测结果。在没有任何有效 HTTP 样本时才回退到历史试播数据，社区投稿不参与家庭排序。

升级原有服务时先备份数据库和配置。旧服务可能不支持 HTTP 指标。

## 按实际网络计算地区参考分

服务端与客户端均默认关闭。可将清单整理和分数计算放在异地服务器。它只处理目录、节目单和回传的测量摘要，不能代替当地移动、联通或电信接入网络。旧的社区页显示原始投稿汇总，不能直接拿它做线路淘汰或收视统计。

1. 从维护台预览中取 `rank-catalog.json` 放在服务器私有目录。运行目录内要有 `quality.py`、`regional_quality.py`、`region_db.py` 和本机可读的地区数据。设置 `KANKAN_RANK_CATALOG` 为批准摘要文件路径。
2. 只有确认当前服务仅由可信本机代理转发、代理端核验了真实来源且外界不能直达源站时，才设置 `KANKAN_TRUST_CF_PROXY=1`。可参考 [Cloudflare 源站访问控制说明](https://developers.cloudflare.com/fundamentals/concepts/cloudflare-ip-addresses/)。接口不会用自报省份、兜底地区头或不明运营商代替实际网区核验。
3. 客户端版本配置可设 `regionalQuality` 为 `true`。用户开启本机测速、自动地区识别且当前网络识别有效时，播放器才会读取 `GET /v1/nearby`。不带省份、运营商、线路地址或设备标识。接口仅返回该网区的线路摘要、分数、状态和短期有效期。用户是否参与上传单独决定。
4. 缺少目录、可信转发链、地区库或足够样本时，不返回地区评分。换网、过期或主动改为手选地区后，播放器只参考当前可用的本机信息。地区结果不能增加新地址，不能永久删除任何频道。

### 样本与恢复

只采用新入库且与实际网区一致、属于批准目录的社区 HTTP 记录。过滤自定义来源和陈旧上报，时间以服务端接收为准，样本时间允许过去 15 分钟至未来 1 分钟。按线路、IPv4 /24 或 IPv6 /56 网段滚动 30 分钟限一次，使用轮换盐计算短期摘要。评分库不保存原始 IP、SSID、直播地址或机型，网段摘要按线路和时间窗隔离。反向代理的访问日志需单独管理。

每个半小时至少需要 3 个独立网段，连续两个时间窗满足门槛才出分。以 [Wilson 95% 下界](https://www.itl.nist.gov/div898/handbook/prc/section2/prc241.htm)估计成功率，按成功请求的耗时中位数最多扣减 20%，最近两个有效窗等权。样本稀少时分数保守，只作为相同本机条件下的参考。门槛是项目的初始选择，需结合实际样本量调整。

- 连续两个有效时间窗通过率均不高于 20%，该网区线路降到备用。恢复期间保留最后一条线路，避免整个频道消失。
- 通过率至少为三分之二时进入恢复观察，连续两个良好时间窗回到正常。没有有效共识满 6 小时后，旧参考过期。做法参考 [Envoy 异常隔离与恢复](https://www.envoyproxy.io/docs/envoy/latest/intro/arch_overview/upstream/outlier)。
- 共享宽带出口可能合并多户，出口地区也可能识别不准。多个独立网络协同上报仍可影响结果。不能用该分数判定用户身份、设备数量或真实播放率。

### 查看地区质量

可在服务器本机只读导出运营报告。将结果保存到维护台私有配置目录的 `regional-scores.json`，进入“地区质量”并点刷新。维护台只展示省份和运营商汇总，超过 6 小时的快照不展示。不要把数据库或原始报告放入公共目录。

```sh
python3 -B server/regional_quality.py --db "$KANKAN_DB" --catalog "$KANKAN_RANK_CATALOG" --out ../inputs/regional-scores.json
```
