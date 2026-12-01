FROM eclipse-temurin:17-jre
WORKDIR /app
COPY src/main/resources/application.properties ./config/application.properties
USER 1001
HEALTHCHECK CMD java -version
CMD ["java", "-version"]
