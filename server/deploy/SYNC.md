# 质量库单向加密备份

只让主机上的质量服务写入 SQLite。接收机保存加密档案，不启动第二个写入服务。解密私钥仅保存在本机。两端使用 Linux 和 Python 3.10 或更新版本，发送端还需要 age 和 OpenSSH 客户端。

## 数据范围

发送端通过同目录的 `state.py` 进行 SQLite 在线备份，包含已提交的 WAL 内容。归档只包含 `quality.sqlite` 和 `quality.sqlite.json`。服务配置、订阅清单、用户目录及 SSH 文件均不参与打包。发送端用接收公钥执行 `age -R`，只向接收机发送加密后的文件。

在发送端为临时工作区预留足够的 tmpfs 空间。快照、tar 与密文会分阶段共存，建议留出至少两份数据库和额外的日志空间。工具拒绝将工作区回退到普通磁盘。若主机启用了交换分区，需另行考虑交换数据的保护。正常退出时会清理本次暂存。

## 接收机

预建由专用接收账号拥有的私有目录，建议权限为 `0700`。将下面的固定命令交给管理员配置为该账号的 OpenSSH 强制命令。程序文件由管理员控制，账号无权修改。禁用交互登录、终端和各类转发。无需在接收机安装解密私钥。

```sh
python3 -B /opt/kankan/receive.py --dir /var/lib/kankan-vault --keep 48
```

接收端拒绝客户端指定的额外命令和终端。每次连接只接受一份档案。长度上限默认 128 MiB，两端可用相同的 `--max-bytes` 调整，最高 512 MiB。接收时校验二进制 age 前缀、声明长度、SHA-256 和流结束位置，通过后才发布权限为 `0600` 的 `quality-<UTC时间>-<密文摘要>.tar.age`。目录需支持硬链接。保留代数可设为 1 至 512，按成功接收的档案数计算。重复提交同一份完好密文不会挤掉另一代。失败传输不触发轮换。

传输帧依次为 8 字节标识 `KKAGEv1\n`（最后一个字节为换行）、8 字节大端无符号长度、32 字节原始 SHA-256 和原样密文。没有远程路径、选项或读取命令。接收端的回执只有 `OK`、长度和十六进制摘要。它确认收到的密文与发送端一致。密钥匹配、归档解密和数据库可恢复性仍需在本机验证。

## 发送端

使用已经配置好主机密钥校验和非交互认证的专用 SSH 别名。公钥文件支持原生 age 收件人和 age 1.4 的混合公钥。默认使用系统 `age`，混合公钥要求 1.4.0 或更新版本。可用 `--age` 指定已校验的绝对路径。指定的程序必须是普通可执行文件，归 root 或执行账号所有，组和其他用户没有写权限，版本至少为 1.4.0。

```sh
python3 -B /opt/kankan/replicate.py once \
  --db /var/lib/kankan/quality.sqlite \
  --recipients /etc/kankan/recipients.txt \
  --ssh-config /etc/kankan/backup-ssh.conf --host kankan-backup \
  --age /opt/kankan-platform/bin/age --work /dev/shm
```

`once` 成功后输出密文字节数和摘要并退出，失败返回非零。需要常驻时将 `once` 改为 `watch`。启动即备份一次，随后每 5 秒比较主库及 WAL 的文件标识、大小与修改信息。第一次变化后默认合并 60 秒内的写入，可用 `--delay` 选择 30 至 90 秒。持续写入不会无限延后备份，传输过程中的新变化会进入下一轮。静止时不重新打包。网络或回执失败时复用同一份密文，重试间隔从 15 秒逐步增加到 5 分钟。重启进程会重新生成首份快照。每个库只运行一个常驻进程，无需其他任务调度。

## 仅在本机恢复演练

通过管理员已有的备份取回流程将密文带回本机，核对发送时记录的密文摘要。接收账号本身没有取回功能。下面的命令在本机仓库根目录执行，`LOCAL_IDENTITY` 和 `ARCHIVE` 分别指向本机身份文件和取回的档案。请使用能够识别该公钥类型的 age 版本。

```sh
set -eu
umask 077
work="$(mktemp -d)"
age -d -i "$LOCAL_IDENTITY" -o "$work/quality.tar" "$ARCHIVE"
tar -xOf "$work/quality.tar" quality.sqlite > "$work/quality.sqlite"
tar -xOf "$work/quality.tar" quality.sqlite.json > "$work/quality.sqlite.json"
python3 -B server/deploy/state.py verify --backup "$work/quality.sqlite"
python3 -B server/deploy/state.py restore --backup "$work/quality.sqlite" --out "$work/recovered.sqlite"
```

恢复工具在新文件上验证大小、摘要、质量表结构及 SQLite 完整性。目标已存在或旁边遗留 SQLite 日志时会拒绝写入。演练完成后妥善保管或清理本机明文工作目录。正式切换前先确认旧主机已停写，保留回退副本，再让新主机接管唯一写入角色。
