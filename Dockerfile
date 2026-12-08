# ==============================================================================
# SOJ Judge Node (soj-sandbox) Multi-Stage Dockerfile
# Java 25 + Spring Boot 4.1 | Supports Docker-out-of-Docker (DooD) multi-language judging
# ==============================================================================

FROM maven:3.9-eclipse-temurin-25 AS builder
WORKDIR /build

# 缓存 Maven 依赖层
COPY pom.xml .
RUN mvn -B -q dependency:go-offline || true

COPY src ./src
RUN mvn -B clean package -DskipTests

FROM eclipse-temurin:25-jre-alpine AS runtime
WORKDIR /app

# curl 用于容器健康检查；tzdata 保证日志时间与后端一致
RUN apk add --no-cache curl tzdata \
    && mkdir -p /var/lib/soj-sandbox/work

ENV TZ=Asia/Shanghai \
    SANDBOX_PORT=8090 \
    SANDBOX_MODE=docker \
    SANDBOX_WORK_DIR=/var/lib/soj-sandbox/work \
    JAVA_OPTS="-Xms128m -Xmx256m -XX:+UseZGC"

COPY --from=builder /build/target/soj-sandbox-*.jar /app/app.jar

EXPOSE 8090

HEALTHCHECK --interval=15s --timeout=5s --start-period=25s --retries=3 \
    CMD curl -sf "http://127.0.0.1:${SANDBOX_PORT}/health" > /dev/null || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
