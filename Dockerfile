# v4 单服务镜像：前端构建 → Maven 打包（前端产物并入 platform-app static）→ JRE 运行。
# 只有一个可部署进程（默认 :8080），主运行依赖为应用 + MySQL + Redis。
FROM node:22-alpine AS frontend
WORKDIR /frontend
COPY frontend/package.json ./
COPY frontend/package-lock.json ./
RUN npm ci --registry=https://registry.npmmirror.com
COPY frontend/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /workspace
COPY pom.xml ./
COPY platform-core/pom.xml platform-core/pom.xml
COPY platform-app/pom.xml platform-app/pom.xml
COPY platform-core/src platform-core/src
COPY platform-app/src platform-app/src
COPY --from=frontend /frontend/dist ./platform-app/src/main/resources/static/
RUN mvn -B -pl platform-app -am -DskipTests package

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /workspace/platform-app/target/platform-app-0.1.0-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
