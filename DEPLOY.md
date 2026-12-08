# SOJ 判题节点部署指南（`soj-sandbox`）

本模块提供 **Java / C / C++ / Python 3 / Go** 五种语言的 Docker 容器隔离判题能力（编译与运行全部在隔离容器内完成），并内置 `Dockerfile`、`docker-compose.yml` 与一键脚本 `deploy.sh`。

## 1. 安全隔离与监控特性

| 维度 | 实现细节 |
| --- | --- |
| 全语言容器隔离 | Java (`eclipse-temurin:25-jdk-alpine`)、C/C++ (`gcc:14-bookworm`)、Python 3 (`python:3.12-alpine`)、Go (`golang:1.23-alpine`) 均采用「每次提交独立临时容器 + `finally` 强制清理」机制。 |
| 权限与网络收紧 | 禁用容器网络 (`networkDisabled=true`)、只读根文件系统 (`readonlyRootfs=true`)、`CAP_DROP ALL`、`no-new-privileges:true`；运行阶段 `/app` 为**只读挂载 (`ro`)**，`/tmp` 使用带 `noexec,nosuid` 的受限 `tmpfs`。 |
| 资源与防炸防护 | 限制内存与 Swap（禁用 Swap）、CPU 核数、PIDs 数量（防 Fork 炸弹）、单用例超时（TLE）与 64KB 输出上限（OLE）。 |
| 精准内存统计与 OOM 识别 | 结合 Docker Stats 采样与 Linux cgroup (`memory.peak` / `memory.max_usage_in_bytes`) 读取，解决 C/C++/Go 毫秒级程序采样漏报 `0 KB` 的问题；自动识别 exit code `137` / `OOMKilled` 判定 `Memory Limit Exceeded`。 |
| Docker-out-of-Docker 路径映射 | 通过 `SANDBOX_WORK_DIR` + `SANDBOX_HOST_WORK_DIR` 自动转换宿主机卷挂载路径，支持 `soj-sandbox` 自身容器化后通过 `/var/run/docker.sock` 拉起同级判题容器。 |

## 2. 快速一键部署

```bash
cd soj-sandbox

# 1. 复制并编辑环境变量（务必修改 SANDBOX_AUTH_SECRET 与后端保持一致）
cp .env.example .env

# 2. 预拉取 5 种语言的基础镜像（避免首次判题等待拉镜）
./deploy.sh pull-images

# 3. 启动单节点（8090）或双节点集群（8090 + 8091）
./deploy.sh up single
# 或分布式集群模式：
./deploy.sh up cluster

# 4. 查看健康状态与日志
./deploy.sh status
./deploy.sh logs judge-node-1
```

## 3. 与 `soj-backend` 对接方式

### 方式 A：单节点直连（最简）
- `.env` 中保持 `NACOS_ENABLED=false`、`NODE_MONITOR_ENABLED=false`。
- `soj-backend` 配置：
  ```bash
  DISTRIBUTED_JUDGE_ENABLED=false
  CODESANDBOX_TYPE=remote
  SANDBOX_REMOTE_URL=http://<节点IP>:8090/executeCode
  SANDBOX_AUTH_SECRET=<与 .env 一致>
  ```

### 方式 B：Nacos 自动发现多节点集群（推荐）
- `.env` 中开启：
  ```bash
  NACOS_ENABLED=true
  NACOS_SERVER_ADDR=<NacosIP>:8848
  NODE_MONITOR_ENABLED=true
  REDIS_HOST=<RedisIP>
  REDIS_PASSWORD=<Redis密码>
  BACKEND_HEARTBEAT_URL=http://<BackendIP>:8081/api/distributed/node/heartbeat
  ```
- 启动 `./deploy.sh up cluster`，`soj-backend` 开启 `NACOS_ENABLED=true` 与 `DISTRIBUTED_JUDGE_ENABLED=true` 后会自动从 `JUDGE_GROUP` 发现节点（默认自动注册 `java, cpp, c, python, go` 全部 5 种语言）。

### 方式 C：扩展更多节点
在 `docker-compose.yml` 中复制 `judge-node-2` 段落，修改 `container_name`、`ports`、`SANDBOX_NODE_ID` 与 `node-3` 工作子目录即可水平扩容。
