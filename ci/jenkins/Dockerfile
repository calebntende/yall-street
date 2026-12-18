FROM jenkins/jenkins:lts-jdk21

USER root
# Build tools the pipeline needs: Maven, Python venv, Docker CLI + Compose v2 plugin, Node (pinned fallback uses npm).
RUN apt-get update \
 && apt-get install -y --no-install-recommends maven python3 python3-venv python3-pip nodejs npm curl ca-certificates docker.io docker-compose-plugin \
 && rm -rf /var/lib/apt/lists/*
USER jenkins

COPY plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt
