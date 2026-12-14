# 质量报告服务容器

本单元仅运行 Python 报告 API 和只读报表页。宿主继续运行原来的 cloudflared 或 HTTPS 代理。没有媒体转发、订阅刷新、定时任务或自动发布。维护台和移动端版本目录不要放进此镜像。

## 运行约定

需要原生 Linux Docker Engine 和 Compose v2。Dockerfile 使用常规 COPY 指令，不依赖 BuildKit。构建上下文为代码仓中的 `server/`，使用 Python 3.10 与 Gunicorn 27.0.1。默认镜像 `kankan-quality:py310-g27.0.1-r1`，服务名 `quality`。分别在 amd64、arm64 主机本地构建可自动选取相应架构。不要把数据库、密钥和私有配置放入构建上下文，也不要使用外部未受信任的构建器。

## 无数据待命

待命主机仅运行与正式服务相同的镜像。它没有生产授权、数据库、地区数据或批准目录，不生成任何服务凭据，也不会复制生产数据。仅回环地址下的 `GET /healthz` 返回 200 和 `{"mode":"standby"}`。其他路径及全部 POST 均返回 503，不会接收样本。这只能验证程序在线，不能作为直接接收生产流量的依据。

从 `server/deploy/` 使用独立的 `compose.standby.yaml`，不要和正式配置叠加。没有生产配置文件时同样可以运行。若镜像已由可信交付流程提供，可跳过第一条构建命令。建议对照镜像摘要核对版本。

```sh
docker compose --env-file /dev/null -f compose.standby.yaml build quality
docker compose --env-file /dev/null -f compose.standby.yaml up -d --no-build --pull never --wait quality
docker compose --env-file /dev/null -f compose.standby.yaml exec -T quality python -B /app/start.py health
```

待命配置固定设置 `KANKAN_QUALITY_STANDBY=1`。保持此主机不接入业务代理、不挂载数据或密钥。正式配置固定设置为 `0`，使用不同的项目名，按 `/v1/region` 的实际响应格式探活，避免将待命响应误作正式服务。

如未来明确授权恢复业务，先在允许接收数据的目标机器上准备下述独立状态和受保护的授权配置。确认原写入端已停写并完成最终一致备份后，在目标机器执行 `docker compose --env-file /dev/null -f compose.standby.yaml stop quality` 释放回环端口，再按正式流程启动并核验。仅切换模式无法恢复业务。若恢复失败且未产生新写入，可停止正式项目并重新启动无数据待命服务。已有新写入时按下文回滚要求保全增量。

## 正式服务变量

在宿主上准备一个仅包含部署变量的配置文件。下表中的路径变量填写宿主机上已存在的绝对路径。

| 变量 | 用途 |
|---|---|
| `KANKAN_QUALITY_ENV_FILE` | 单独的服务环境文件，归 root 管理，权限 0600 |
| `KANKAN_QUALITY_STATE_DIR` | 独占的本机持久目录，权限 0700，所有者为下列 UID、GID。数据库文件名为 `quality.sqlite` |
| `KANKAN_QUALITY_REGION_FILE` | 只读的 `regions.bin`，保留配套的 ip2region 许可证 |
| `KANKAN_QUALITY_CATALOG_FILE` | 只读的 `rank-catalog.json`，使用当前已审核的线路目录 |
| `KANKAN_QUALITY_UID`、`KANKAN_QUALITY_GID` | 宿主上分配给本服务的非零专用数字身份，缺省均为 10001。不要复用其他服务的身份或动态 UID |
| `KANKAN_QUALITY_PORT` | 只在宿主回环地址监听，缺省 18761。预演时改成另一个空闲的非特权端口 |
| `KANKAN_QUALITY_HEALTH_INTERVAL` | 探活间隔，默认 60s |
| `KANKAN_QUALITY_IMAGE` | 可选的本地镜像标签，发版时使用唯一版本并保留上一镜像 |
| `KANKAN_QUALITY_INIT` | 缺省 0，拒绝缺失或空数据库。仅全新部署首次建库可设为 1，首次成功后改回 0 并重建容器 |

服务环境文件中仅提供独立的 `KANKAN_HOME_READ_TOKEN`、`KANKAN_HOME_WRITE_TOKEN`，以及按需启用的 `KANKAN_TRUST_CF_PROXY=1`。沿用原授权时通过受控渠道保留原值，轮换时同时更新对应调用端。Compose 由有权读取此文件的 root 进程运行，它将值注入服务进程。无需给容器用户开放环境文件。Docker 管理权限可读取容器环境，不要将完整的 Compose 渲染结果、容器详情或环境转储到日志中。使用独立的 URL 安全 Base64 令牌，避免引号或变量替换改变已有值。

地区表和审批文件须允许专用身份读取，不应对外公开。宿主对单文件挂载执行原子替换后，要重新创建本服务容器，确保读取新文件。订阅清单与批准目录应按同批次维护。可参考[报告服务部署说明](../README.md)生成地区表和批准目录。

## 本地预演与切换

1. 在原主机通过 SQLite 在线备份取得一致快照。将快照放入单独的预演状态目录，数据库文件权限设为 0600，目录及文件的数字所有者与该服务一致。不能直接复制写入中的 WAL 主文件、挂载旧服务的活动目录或让两个进程同时写不同副本。
2. 从 `server/deploy/` 运行下列命令。`DEPLOY_SETTINGS` 指向预演用部署配置文件，`QUALITY_PROJECT` 为独立的预演项目名。检查当前 shell 未残留其他环境的同名变量，避免覆盖文件配置。

   ```sh
   docker compose --env-file "$DEPLOY_SETTINGS" -p "$QUALITY_PROJECT" config --quiet
   docker compose --env-file "$DEPLOY_SETTINGS" -p "$QUALITY_PROJECT" build quality
   docker compose --env-file "$DEPLOY_SETTINGS" -p "$QUALITY_PROJECT" up --no-build --pull never --wait -d quality
   docker compose --env-file "$DEPLOY_SETTINGS" -p "$QUALITY_PROJECT" ps quality
   ```

3. 容器以非 root 用户启动，先检查目录权限、已有库的报告表和 SQLite 完整性，再校验地区数据与批准目录。旧库只需已有任一报告表，后端启动时可补齐缺失的表。Gunicorn 启动和报表查询都会清理部分过期行，因此预演必须使用副本。健康检查仅向本机 `/v1/region` 发起 GET，不携带认证信息、不读写真实样本。健康状态只确认进程响应，不能证明地区结果或数据库内容准确。
4. 分别核对四类报告的近七天计数与最新时间、地区投票及轮换盐是否存在。限流状态驻留单 worker 内存，重启会重置。确认可信入口核验转发地址，反向代理保留授权头、查询参数及请求长度，不缓存报告。仅在已核验的入口和可信宿主环境下启用代理信任。host 网络会与宿主共享网络命名空间，回环监听并不隔离其他本机进程。
5. 预演通过后用下列命令关闭预演实例。正式切换前阻止旧端继续接受写入，等待在途请求完成，重新在线备份并恢复到独立正式状态目录。检查原回环端口已释放，再用正式配置和独立项目名运行同一组命令。只允许一个活动写入端。异地副本若尚未同步新增数据，不得直接接收流量。

   ```sh
   docker compose --env-file "$DEPLOY_SETTINGS" -p "$QUALITY_PROJECT" stop quality
   ```

6. 回滚时停止该项目的写服务，先保全切换后的新记录；如已接收新写入，须将最新一致快照和兼容配置带回旧端再恢复服务。不要直接恢复切换前的旧数据库。保留宿主代理和其他项目，勿执行全局清理或移除状态目录。

服务默认单 worker、两线程，绑定 `127.0.0.1:18761`，不可横向增加 worker 规避限流。根文件系统为只读，仅状态目录和 16 MiB 的容器临时空间可写。本地容器日志按每份 5 MiB、最多 3 份轮转，不启用访问日志。上游代理日志另行管理。源站服务地址、服务实际所在地、更新站和订阅站的配置互相独立，变更前应检查客户端兼容性及地区披露。
