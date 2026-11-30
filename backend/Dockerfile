FROM eclipse-temurin:21.0.13_9-jre-alpine@sha256:ac05c3c42b7c2f1a52c9bd52f01041fa1958231b15ebeae7420429cbc5baf474

RUN addgroup -S -g 10001 workdone && adduser -S -D -H -u 10001 -G workdone workdone
WORKDIR /app
COPY --chmod=0444 build/libs/workdone-backend.jar /app/app.jar
USER 10001:10001
EXPOSE 8080

ENTRYPOINT ["java", "-Xms64m", "-Xmx320m", "-XX:ActiveProcessorCount=1", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
