# Packages the built server jar (target/team-skeleton.jar) into a container image.
# The CMD can be overridden: the deployment pipeline runs com.neueda.leap.migration.FlywayMigrationMain from this image.
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY target/team-skeleton.jar app.jar
ENTRYPOINT ["java"]
CMD ["-jar", "app.jar"]
