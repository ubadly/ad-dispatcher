# 多阶段构建：国内镜像源 + 镜像瘦身
FROM golang:1.22-alpine AS builder

# 国内 Go 模块代理
ENV GOPROXY=https://goproxy.cn,direct
ENV CGO_ENABLED=0

WORKDIR /build
COPY go.mod go.sum ./
RUN go mod download

COPY . .
RUN go build -ldflags="-s -w" -o /out/server ./cmd/server

# 运行阶段：最小化
FROM alpine:3.20

RUN apk add --no-cache ca-certificates tzdata ffmpeg \
    && ln -sf /usr/share/zoneinfo/Asia/Shanghai /etc/localtime \
    && echo "Asia/Shanghai" > /etc/timezone

WORKDIR /app
COPY --from=builder /out/server /app/server
COPY migrations/ /app/migrations/

# 数据目录（volume 挂载）
RUN mkdir -p /app/assets /app/logs

EXPOSE 8080

ENTRYPOINT ["/app/server"]
