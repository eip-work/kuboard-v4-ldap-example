# syntax=docker/dockerfile:1

# ---------- build ----------
FROM docker.m.daocloud.io/library/maven:3.9-eclipse-temurin-21 AS builder
ARG KUBOARD_LDAP_EXAMPLE_VERSION="0.0.1-SNAPSHOT"
WORKDIR /app

# 先解析依赖再拷源码：改代码不会让依赖层失效
COPY ./pom.xml /app/pom.xml
RUN mvn -B -q -DskipTests dependency:resolve

COPY ./src /app/src
RUN mvn -B -Drevision=${KUBOARD_LDAP_EXAMPLE_VERSION} -DskipTests clean package

# ---------- runtime ----------
# 说明：原镜像 openjdk:17-ea-33-slim 是 2021 年的 Early Access + Debian 10（已 EOL），
# 换成仍在维护的 Temurin 21（LTS）。alpine 版自带 busybox wget，可直接做 healthcheck。
FROM docker.m.daocloud.io/library/eclipse-temurin:21-jre-alpine
ARG KUBOARD_LDAP_EXAMPLE_VERSION="0.0.1-SNAPSHOT"

ENV LANG=C.UTF-8 \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -Duser.timezone=Asia/Shanghai"

WORKDIR /app
RUN addgroup -S kuboard && adduser -S -G kuboard -h /app kuboard
COPY --from=builder --chown=kuboard:kuboard \
  /app/target/kuboard-v4-ldap-example-${KUBOARD_LDAP_EXAMPLE_VERSION}.jar /app/app.jar

USER kuboard
EXPOSE 9090
HEALTHCHECK --interval=15s --timeout=3s --start-period=40s --retries=5 \
  CMD wget -qO- http://127.0.0.1:9090/actuator/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
