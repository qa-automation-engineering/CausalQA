FROM eclipse-temurin:21-jre-jammy@sha256:a1f290685211bdddc1bae17d9de360807e6e2c21db84111d9420416786905e9c
WORKDIR /data
RUN mkdir -p /opt/causalqa /data && chown -R 10001:10001 /data
ARG JAR_FILE=causalqa.jar
COPY --chown=10001:10001 ${JAR_FILE} /opt/causalqa/causalqa.jar
USER 10001:10001
ENTRYPOINT ["java","-Xmx384m","-jar","/opt/causalqa/causalqa.jar"]
CMD ["--help"]
HEALTHCHECK --interval=10s --timeout=5s --start-period=20s --retries=6 CMD ["java","-Xmx64m","-jar","/opt/causalqa/causalqa.jar","health","--port","18780"]
