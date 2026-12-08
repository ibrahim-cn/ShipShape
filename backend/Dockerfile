FROM maven:3.9.14-eclipse-temurin-17@sha256:674de0df5a38cfe793a587829a181835f8af3ea1f556be7172e0aa547274bcc9 AS build
WORKDIR /build
COPY pom.xml ./
COPY src/main ./src/main
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre-noble@sha256:115348f555cbf3025f5e4815e942538d642038a74976b6236cd6130f3b039004
WORKDIR /app
COPY --from=build /build/target/backend-0.0.1-SNAPSHOT.jar /app/shipshape.jar
USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=3s --start-period=20s --retries=3 CMD ["curl", "--fail", "--silent", "--max-time", "2", "http://127.0.0.1:8080/api/health"]
ENTRYPOINT ["java", "-jar", "/app/shipshape.jar"]
