# 一次性内容处理

每次运行一个任务，结束后退出。镜像只带生成器、校验器和仓库的 `example.org` 演示数据。没有定时任务、监听端口或发布步骤。实际配置、订阅、缓存和生成结果都留在外部目录。

## 在仓库根目录构建和离线演练

```sh
docker build -f deploy/content/Dockerfile -t kankan-content:2.1.2 .
docker run --rm --network none --memory=640m --memory-swap=640m \
  --read-only --tmpfs /tmp:rw,nosuid,nodev,noexec,size=16m,mode=1777 \
  kankan-content:2.1.2
```

默认命令 `sample` 无需挂载目录。它用临时目录执行示例生成与校验，打印两份清单和节目单的统计，随即清理。构建时需要 Node 22 基础镜像和锁定的 npm 依赖，离线主机可用 `docker save` 与 `docker load` 搬运同架构的成品镜像。跨架构可在对应主机重新构建。

## 按需生成候选内容

在仓库外准备两个互不嵌套的目录。输入目录只读，放一份 [生成器配置](../../README.md) `sources.json`（也接受单独的 `profile.json`）及其引用的本地文件。相对路径以配置所在目录为准。本地输入必须留在该目录内，请勿使用符号链接。输出目录单独可写，勿挂到正在对外提供订阅的目录。

下面的示例读取自备的 `cn.m3u` 和 `guide.xml`，文件内的节目时间应覆盖今天或明天。

```json
{
  "playlists": { "cn": [{ "file": "cn.m3u" }] },
  "epg": [{ "file": "guide.xml" }],
  "epgWindow": "current"
}
```

Linux 下用拥有这些目录读写权限的普通用户设置绝对路径。Compose 不会代建宿主目录。

```sh
export KANKAN_CONTENT_INPUT="$HOME/kankan-input"
export KANKAN_CONTENT_OUTPUT="$HOME/kankan-candidates"
export KANKAN_CONTENT_UID="$(id -u)"
export KANKAN_CONTENT_GID="$(id -g)"
mkdir -p -m 700 "$KANKAN_CONTENT_OUTPUT"
docker compose -f deploy/content/compose.yaml run --rm content update
```

`update` 复用原生成器和校验器，按配置融合清单及节目单，输出到全新的 `update-*` 子目录。它不继承宿主的探测服务、家庭质量凭据或发布变量。若配置了在线输入，只在执行相应任务时按需获取。输出可能包含原始播放地址，请保留在私有目录。

只需更新节目单时单独执行以下命令。

```sh
docker compose -f deploy/content/compose.yaml run --rm content guide
```

`guide` 复用 `refreshGuide`，按已配置分组读取输入目录中的 `cn.m3u`、`hn.m3u` 频道名及配置中的额外频道。它只取节目单，不下载订阅清单或试播。新建的 `guide-*` 目录含 `epg.xml` 和 `report.json`，覆盖北京时间今天、明天和跨零点未结束的节目。符合缓存条件的节目单可在输出目录的 `guide-cache` 中复用。

标准输出只报告目录名和统计。退出码为零后再检查本轮候选目录，旧批次和正在使用的播放地址保持原样。更新失败时先检查挂载、权限和输入有效性。

## 小内存主机

Compose 限制单任务内存为 640 MiB、CPU 为 0.8 核，Node 老生代堆上限为 384 MiB。1 GiB 主机建议串行执行，保留系统和常驻服务的内存。超大节目单可分批处理或移至资源更充足的主机。首次使用先运行离线演练。
