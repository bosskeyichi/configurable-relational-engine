# graph-service 镜像（多阶段构建，产物只含 jar + JRE17）
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build

# 依赖走阿里云镜像（老板要求）
COPY settings.xml /root/.m2/settings.xml
COPY pom.xml .
RUN mvn -B -q dependency:go-offline || true
COPY src ./src
RUN mvn -B -q clean package -DskipTests

FROM eclipse-temurin:17-jre-jammy
WORKDIR /app
ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-Xms256m -Xmx768m -XX:+UseG1GC"
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
COPY --from=build /build/target/graph-service.jar /app/graph-service.jar
EXPOSE 8084
HEALTHCHECK --interval=20s --timeout=5s --retries=10 --start-period=60s \
  CMD curl -fsS http://localhost:8084/actuator/health || exit 1
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/graph-service.jar"]
