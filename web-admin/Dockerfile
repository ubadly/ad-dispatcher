# 依赖：不安装
FROM alpine:3.20 AS build

# 使用国内 npm 镜像
WORKDIR /build

# web-admin 构建需要 npm；这里采用 node 镜像
FROM node:20-alpine AS web-build

WORKDIR /build
ENV NPM_CONFIG_REGISTRY=https://registry.npmmirror.com

COPY package.json package-lock.json* ./
RUN npm install --no-audit --no-fund

COPY . .
RUN npm run build

# Nginx 运行阶段
FROM nginx:1.27-alpine

RUN rm -rf /usr/share/nginx/html/*
COPY --from=web-build /build/dist/ /usr/share/nginx/html/

# 自定义 nginx 配置（保留 TLS 1.2）
COPY nginx.conf /etc/nginx/conf.d/default.conf

EXPOSE 80

CMD ["nginx", "-g", "daemon off;"]
