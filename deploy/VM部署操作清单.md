# VM 部署操作清单（2026-12-07 修订）

前提：Ubuntu 虚拟机已拿到 IP（示例 localhost），能 ping 通外网。

## 一、把代码传到 VM

在 Windows 物理机 PowerShell 执行（VM 需装 openssh-server）：

```powershell
scp -r D:\zuoye\xiang_mu hsy@localhost:~/xiang_mu
```

没装 SSH 就用 VMware 共享文件夹：虚拟机设置 → 选项 → 共享文件夹 → 总是启用 → 添加 D:\zuoye\xiang_mu，然后 VM 里：

```bash
cp -r /mnt/hgfs/xiang_mu ~/xiang_mu
```

## 二、VM 里安装 Docker

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER
newgrp docker    # 重新登录也行
docker compose version   # 确认 v2 插件，必须成功
```

## 三、配环境变量

```bash
cd ~/xiang_mu
cp deploy/.env.full.example deploy/.env.full
vim deploy/.env.full
```

必改项（生成命令直接贴到 shell 里执行，把输出填进对应行）：

```bash
openssl rand -base64 48     # → JWT_SECRET（≥32 字节）
openssl rand -hex 24        # → GRAPH_INTERNAL_TOKEN
```

| 变量 | 填什么 |
|---|---|
| PG_PASSWORD | 数据库口令，自己定 |
| NEO4J_PASSWORD | Neo4j 口令，自己定 |
| REDIS_PASSWORD | Redis 口令，自己定 |
| MINIO_ROOT_PASSWORD | MinIO 口令，自己定 |
| JWT_SECRET | 上面第一条命令的输出 |
| GRAPH_INTERNAL_TOKEN | 上面第二条命令的输出 |
| NOTIFY_WS_ALLOWED_ORIGINS | `http://localhost`（VM 的 IP，不带 :80） |
| WEB_BIND | 保持 `0.0.0.0:80` |
| DEMO_PWD_ADMIN | admin 的明文口令，用于档案同步；不填会跳过档案同步 |

其余保持默认。

## 四、一键部署

```bash
bash scripts/deploy-up.sh
```

脚本自动做：前置检查 → 启动 17 容器 → 等 healthy → 灌三场景数据（校园 1000 / 企业 500 / 医院 300）→ 同步 62 条学生档案 → 跑 pagerank/lpa/wcc → 健康检查。

耗时约 5-10 分钟。成功标志：最后打印 `== 结果：PASS=N FAIL=0 SKIP=M ==`。

## 五、验证

```bash
bash scripts/deploy-health.sh
bash scripts/deploy-health.sh --host localhost   # 局域网视角，必须做
```

## 六、多设备访问

所有设备访问 `http://localhost`（不带端口），且必须连同一个网络。

## 七、常见失败

| 现象 | 原因 | 处理 |
|---|---|---|
| 前置检查报缺变量 | .env.full 没填或有 change-me 占位 | 按第三节逐项填 |
| JWT_SECRET 长度不足 | 填的短了 | 用 openssl rand -base64 48 重生成 |
| 端口被占 | VM 里 80/8080 被别的程序占 | `sudo ss -ltnp | grep ':80 '` 查占用 |
| 页面能开但通知连不上 | NOTIFY_WS_ALLOWED_ORIGINS 填错 | 必须是 VM 的 IP，不带 :80 |
| 大屏学生数不是 120 | 档案同步跳过 | 设 DEMO_PWD_ADMIN 后重跑 deploy-up.sh |
| 某个容器 unhealthy | 冷启动慢或服务真挂了 | `docker compose -f deploy/docker-compose.full.yml logs --tail=80 <服务名>` |
