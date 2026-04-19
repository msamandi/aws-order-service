# ─── Stage 1: Build ───────────────────────────────────────────────────────────
FROM maven:3.9.6-eclipse-temurin-17 AS builder

WORKDIR /app

# Cache dependencies first
COPY pom.xml .
RUN mvn dependency:go-offline -q

# Build the application
COPY src ./src
RUN mvn package -DskipTests -q

# ─── Stage 2: Runtime ─────────────────────────────────────────────────────────
FROM eclipse-temurin:17-jre-jammy

LABEL org.opencontainers.image.title="aws-order-service"
LABEL org.opencontainers.image.description="Order REST API – Spring Boot + DynamoDB + SQS/SNS"

# Create a non-root user for security.
# --create-home ensures /home/appuser exists so the AWS SDK can find
# ~/.aws/credentials when the directory is mounted at runtime.
RUN groupadd --gid 1001 appgroup && \
    useradd  --uid 1001 --gid appgroup --create-home appuser

WORKDIR /app

COPY --from=builder /app/target/aws-order-service-*.jar app.jar

# Health-check using the actuator endpoint
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD curl -f http://localhost:8080/actuator/health || exit 1

USER appuser

EXPOSE 8080

ENTRYPOINT ["java", \
  "-XX:+UseContainerSupport", \
  "-XX:MaxRAMPercentage=75.0", \
  "-Djava.security.egd=file:/dev/./urandom", \
  "-jar", "app.jar"]
