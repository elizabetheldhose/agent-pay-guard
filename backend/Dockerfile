# Runtime image only: the jar is built by CI (mvn clean verify, JDK 25) and copied in.
# Hardened Red Hat UBI base image for the AWS/ECS deployment (needs `docker login registry.redhat.io`).
# NOTE: confirm this tag exists in your registry access; the jar targets Java 25 (release 25).
FROM registry.redhat.io/ubi9/openjdk-25-runtime:latest

WORKDIR /deployments

# Non-root user (UID 185 is the default non-root user in Red Hat OpenJDK images)
COPY --chown=185:0 target/fraud-forensic-service-0.0.1-SNAPSHOT.jar app.jar
USER 185

EXPOSE 8080

# Bind to the container's own interface (never 0.0.0.0). On ECS Fargate (awsvpc) the task's
# private IP is the last entry in /etc/hosts; the security group only admits the load balancer.
ENTRYPOINT ["/bin/sh", "-c", "exec java -XX:MaxRAMPercentage=75 -jar app.jar --server.address=$(awk 'END{print $1}' /etc/hosts)"]
