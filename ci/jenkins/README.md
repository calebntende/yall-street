# Optional local Jenkins

Use an existing approved Jenkins if you have one (see [docs/jenkins-ci-cd.md](../../docs/jenkins-ci-cd.md)).
This stack is for when you need an isolated one. It is **not** started by anything in the repository.

```bash
docker compose -f ci/jenkins/docker-compose.yml up -d --build   # UI on http://127.0.0.1:8081
```

- Data lives in the named volume `yall-jenkins_jenkins_home` (persistent; `down` keeps it, `down -v` deletes it).
- Plugins come from [plugins.txt](plugins.txt). Complete the setup wizard, then follow
  "Multibranch pipeline setup" in the docs.
- Binds to loopback only; put a TLS reverse proxy in front before exposing it for webhooks.

## Docker access and security

Pipeline stages need Docker on Linux agents (on Windows agents the container stages are optional; see the Windows section of the main docs). The socket mount is **commented out** because access to `docker.sock` is
root-equivalent on the host. Options, safest first: a dedicated disposable agent VM with Docker; a rootless /
remote Docker daemon (`DOCKER_HOST`) used only by this Jenkins; mounting the socket only when every branch and PR
author is trusted. Never enable PR builds from untrusted forks with Docker access.

This stack has not been built or started in this repository's validation (the shared VM already runs an
approved Jenkins and has limited memory).
