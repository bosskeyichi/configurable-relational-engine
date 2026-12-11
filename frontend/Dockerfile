# 个人关系智能引擎 · 前端镜像（多阶段构建）
# 归属：T4e（frontend）交付镜像定义，docker-compose 编排由 T5（backend）引用
# 国内镜像源：默认走 daocloud 加速；若拉取失败，用 --build-arg REGISTRY=docker.io/ 切回官方源

ARG REGISTRY=docker.m.daocloud.io/library/

# ---------- 阶段 1：构建 ----------
FROM ${REGISTRY}node:20-alpine AS builder
WORKDIR /app

# 包管理器固定为 pnpm：corepack 按 package.json 的 packageManager 字段激活，
# 版本与本机 CI 一致，避免镜像里装出另一套依赖树
RUN corepack enable && corepack prepare pnpm@10.26.0 --activate

# 依赖走国内镜像（老板明确要求）
RUN pnpm config set registry https://registry.npmmirror.com

# 先只拷贝依赖清单，利用 Docker 层缓存：源码改动不触发重新装包
COPY package.json pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile

COPY . .

# 构建期注入接口前缀：容器内经 nginx 反代 /api 与 /ws，故用相对路径即可
ARG VITE_DATA_MODE=real
ENV VITE_DATA_MODE=${VITE_DATA_MODE}
RUN pnpm run build

# ---------- 阶段 2：运行 ----------
FROM ${REGISTRY}nginx:1.27-alpine AS runner

LABEL org.opencontainers.image.title="campus-talent-web" \
      org.opencontainers.image.description="个人关系智能引擎前端（学生端/管理后台/数据大屏）" \
      org.opencontainers.image.source="T4e frontend"

COPY --from=builder /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf

# 健康检查：探活首页（供 compose 的 depends_on/healthcheck 使用）
HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -q -O /dev/null http://127.0.0.1/ || exit 1

EXPOSE 80
CMD ["nginx", "-g", "daemon off;"]