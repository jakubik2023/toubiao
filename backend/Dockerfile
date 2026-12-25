# 运行时镜像：先在宿主机执行 `mvn -q -DskipTests package` 生成 target/ai-bidding-server.jar
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd -m -u 10001 appuser || true
COPY target/ai-bidding-server.jar /app/app.jar
COPY docker/entrypoint.sh /app/entrypoint.sh
RUN chmod 755 /app/entrypoint.sh && mkdir -p /app/data && chown -R appuser:appuser /app
USER appuser
EXPOSE 8080
ENTRYPOINT ["/app/entrypoint.sh"]
