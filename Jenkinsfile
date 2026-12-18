// Y'all Street CI/CD pipeline (declarative, multibranch + pull-request aware).
// All real work lives in ci/scripts so every stage can be reproduced on a developer machine, on Linux (*.sh) and on
// Windows (*.ps1, no Bash/WSL needed):
//   bash ci/scripts/<script>.sh      |      powershell -File ci\scripts\<script>.ps1   (see docs/jenkins-ci-cd.md)
// Optional features map onto the application's EXISTING configuration (APP_KAFKA_ENABLED, WS_RELAY_ENABLED,
// PYTHON_INTELLIGENCE_ENABLED); no new application flags are introduced and all of them default to OFF.

// Branches that may publish/deploy. Pull requests and every other branch are "untrusted".
def APPROVED_DEPLOY_BRANCHES = /^(main|release\/.+)$/

// Runs the native CI script for the current agent; Windows exit code 3 means an optional Docker prerequisite is missing.
def ci(String name, String label = null) {
    def base = name.replaceFirst(/\.sh$/, '')
    def file = isUnix() ? "ci/scripts/${base}.sh" : "ci\\scripts\\windows\\${base}.ps1"
    int rc = 0
    try {
        if (isUnix()) {
            // Per-script wall-clock timing (archived in stage-timings.csv) plus before/after resource snapshots.
            sh label: label ?: base, script: """#!/usr/bin/env bash
set -Eeuo pipefail
bash ci/scripts/diagnostics.sh 'before ${base}' || true
start=\$(date +%s)
rc=0
bash ${file} || rc=\$?
secs=\$(( \$(date +%s) - start ))
echo "[ci][timing] ${base} finished in \${secs}s (exit \$rc)"
mkdir -p "\${CI_REPORT_DIR:-.ci/reports}"
echo "${base},\${secs},\$rc" >> "\${CI_REPORT_DIR:-.ci/reports}/stage-timings.csv"
bash ci/scripts/diagnostics.sh 'after ${base}' || true
exit \$rc"""
        } else {
            rc = bat label: label ?: base, returnStatus: true, script: "@powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File ${file}"
        }
    } catch (err) {
        echo "PIPELINE FAILURE: ${file} failed on node '${env.NODE_NAME}' in stage '${env.STAGE_NAME}'. See the log above for the first [ci] ERROR line."
        throw err
    }
    if (rc == 3 && !params.REQUIRE_DOCKER_STAGES) {
        unstable("Stage '${env.STAGE_NAME}' could not run completely: Docker is not available on this Windows agent. See the [ci] ERROR line above; the checks were NOT performed.")
    } else if (rc != 0) {
        echo "PIPELINE FAILURE: ${file} exited with code ${rc} in stage '${env.STAGE_NAME}'. See the first [ci] ERROR line above."
        error "ci script ${name} failed with exit code ${rc}"
    }
}

// Runs a one-line command on any agent type and returns trimmed stdout.
def capture(String command) {
    return (isUnix() ? sh(script: command, returnStdout: true) : bat(script: "@${command}", returnStdout: true)).trim()
}

// True when this node has a reachable Docker daemon and Docker Compose v2.
def dockerUsable() {
    def cmd = 'docker info >/dev/null 2>&1 && docker compose version >/dev/null 2>&1'
    return isUnix() ? sh(returnStatus: true, script: cmd) == 0
                    : bat(returnStatus: true, script: '@docker info >nul 2>&1 && docker compose version >nul 2>&1') == 0
}

def shellOut(String unixCmd, String winCmd) {
    return (isUnix() ? sh(returnStdout: true, script: unixCmd) : bat(returnStdout: true, script: "@${winCmd}")).trim()
}

pipeline {
    // Node label of the build agent: 'linux-docker' (Bash + Docker) or 'windows-native' (PowerShell, Docker optional).
    agent { label params.AGENT_LABEL ?: 'linux-docker' }

    options {
        timestamps()
        timeout(time: 120, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '20', artifactNumToKeepStr: '5'))
        // One build at a time per branch/PR job; different branches run concurrently with unique Compose projects.
        disableConcurrentBuilds()
        skipDefaultCheckout(true)
    }

    parameters {
        string(name: 'AGENT_LABEL', defaultValue: 'linux-docker', description: "Jenkins node label to build on: 'linux-docker' (Linux + Docker, full pipeline) or 'windows-native' (Windows PowerShell; compile and unit tests, container stages reported unavailable without Docker).")
        booleanParam(name: 'ENABLE_KAFKA', defaultValue: false, description: 'Start a Kafka broker and run the backend with APP_KAFKA_ENABLED=true. Failures fail the build.')
        booleanParam(name: 'ENABLE_RABBITMQ', defaultValue: false, description: 'Start RabbitMQ (STOMP plugin) and run the backend with WS_RELAY_ENABLED=true. Failures fail the build.')
        booleanParam(name: 'ENABLE_ADVANCED_INSIGHTS', defaultValue: false, description: 'Run the Python Insights service and set PYTHON_INTELLIGENCE_ENABLED=true. Failures fail the build.')
        booleanParam(name: 'RUN_INTEGRATION_TESTS', defaultValue: true, description: 'Run PostgreSQL/Flyway/API/STOMP integration tests (stage 4).')
        booleanParam(name: 'RUN_E2E_TESTS', defaultValue: false, description: 'Run the end-to-end suite. The repository currently defines none, so enabling this fails with a clear message until one exists.')
        booleanParam(name: 'DEPLOY_TO_AWS', defaultValue: false, description: 'Release to existing AWS infrastructure. Only honoured on approved branches (main, release/*), never on pull requests, and requires manual approval.')
        booleanParam(name: 'REQUIRE_DOCKER_STAGES', defaultValue: false, description: 'Windows agents only: fail (instead of marking UNSTABLE) when a Docker-based stage cannot run because Docker is not installed. Linux agents always require Docker.')
        booleanParam(name: 'PARALLEL_BUILDS', defaultValue: true, description: 'Build frontend, backend and Python service in parallel. Disable on small agents (low memory).')
    }

    environment {
        ENABLE_KAFKA             = "${params.ENABLE_KAFKA}"
        ENABLE_RABBITMQ          = "${params.ENABLE_RABBITMQ}"
        ENABLE_ADVANCED_INSIGHTS = "${params.ENABLE_ADVANCED_INSIGHTS}"
        // CI_STATE_DIR / CI_REPORT_DIR are set per node in the Checkout stage (no Windows path on Linux, nor the reverse).
        // Java (JAVA_21_HOME) and Python (CI_PYTHON_EXE) come from each node's own environment variables.
        // Caches live in the agent user's home (~/.m2, ~/.npm, ~/.cache/pip, ~/.ci-tools for scanners + Trivy DB) and are shared safely between builds.
        CI                       = 'true'
    }

    stages {
        stage('Checkout') {
            options { timeout(time: 10, unit: 'MINUTES') }
            steps {
                script {
                    dir('.ci') { deleteDir() }
                    def sep = isUnix() ? '/' : '\\'
                    env.CI_STATE_DIR = "${env.WORKSPACE}${sep}.ci"
                    env.CI_REPORT_DIR = "${env.WORKSPACE}${sep}.ci${sep}reports"
                    dir('.ci/reports') { writeFile file: '.keep', text: '' }
                    def scmVars = checkout scm
                    env.GIT_COMMIT = scmVars.GIT_COMMIT ?: capture('git rev-parse HEAD')
                    env.GIT_SHORT = env.GIT_COMMIT.take(8)
                    env.IMAGE_TAG = "${env.GIT_SHORT}-${env.BUILD_NUMBER}"
                    // Keep the Compose project readable while disambiguating job names that sanitize identically.
                    def jobSlug = (env.JOB_NAME ?: 'job').toLowerCase().replaceAll(/[^a-z0-9]+/, '-').replaceAll(/^-+|-+$/, '').take(24)
                    long jobHash = (env.JOB_NAME ?: 'job').hashCode() & 0xFFFFFFFFL
                    env.CI_PROJECT = "yallci-${env.BUILD_NUMBER}-${jobSlug}-${jobHash}"
                    env.DOCKER_AVAILABLE = dockerUsable() ? 'true' : 'false'
                    env.CI_AGENT_OS = isUnix() ? 'linux' : 'windows'
                    def branchName = (env.BRANCH_NAME ?: scmVars.GIT_BRANCH ?: env.GIT_BRANCH ?: '').toString()
                    branchName = branchName.replaceFirst(/^refs\/heads\//, '')
                    branchName = branchName.replaceFirst(/^refs\/remotes\/origin\//, '')
                    branchName = branchName.replaceFirst(/^origin\//, '')
                    env.IS_TRUSTED = (!env.CHANGE_ID && branchName ==~ APPROVED_DEPLOY_BRANCHES) ? 'true' : 'false'
                    currentBuild.displayName = "#${env.BUILD_NUMBER} ${env.GIT_SHORT}"
                    echo "Commit ${env.GIT_COMMIT} | build ${env.BUILD_NUMBER} | branch ${branchName ?: 'n/a'} | PR ${env.CHANGE_ID ?: 'no'} | trusted=${env.IS_TRUSTED} | image tag ${env.IMAGE_TAG} | compose project ${env.CI_PROJECT} | node ${env.NODE_NAME} (${env.CI_AGENT_OS}) | docker=${env.DOCKER_AVAILABLE}"
                    if (params.DEPLOY_TO_AWS && env.IS_TRUSTED != 'true') {
                        error "DEPLOY_TO_AWS was requested for '${branchName ?: 'this job'}' (PR: ${env.CHANGE_ID ?: 'no'}). Deployments are only allowed from approved branches (main, release/*), never from pull requests or feature branches."
                    }
                }
            }
        }

        stage('Validate Environment') {
            options { timeout(time: 5, unit: 'MINUTES') }
            steps { script { ci('validate-env.sh') } }
        }

        stage('Security Tool Preflight') {
            // Installs the pinned scanners user-locally when absent (idempotent, ~/.ci-tools or $CI_TOOLS_DIR) and
            // fails fast when one is missing, before the expensive build stages. Trivy DBs are cached in that
            // directory and refreshed only when stale.
            when { expression { isUnix() } }
            options { timeout(time: 15, unit: 'MINUTES') }
            steps { script { ci('security-preflight.sh') } }
        }

        stage('Build') {
            options { timeout(time: 40, unit: 'MINUTES') }
            steps {
                script {
                    def builds = [:]
                    builds['Angular frontend'] = {
                        stage('Angular frontend') {
                            try {
                                timeout(time: 25, unit: 'MINUTES') { ci('build-frontend.sh') }
                            } finally {
                                junit testResults: '.ci/reports/frontend-junit.xml', allowEmptyResults: true
                            }
                            archiveArtifacts artifacts: '.ci/frontend-dist.tgz', fingerprint: true
                        }
                    }
                    builds['Spring Boot backend'] = {
                        stage('Spring Boot backend') {
                            try {
                                timeout(time: 25, unit: 'MINUTES') { ci('build-backend.sh') }
                            } finally {
                                junit testResults: 'server/target/surefire-reports/*.xml', allowEmptyResults: true
                            }
                            archiveArtifacts artifacts: 'server/target/team-skeleton.jar', fingerprint: true
                        }
                    }
                    builds['Python Insights'] = {
                        stage('Python Insights') {
                            try {
                                timeout(time: 15, unit: 'MINUTES') { ci('build-insights.sh') }
                            } finally {
                                junit testResults: '.ci/reports/insights-junit.xml', allowEmptyResults: true
                            }
                        }
                    }
                    // Parallel only when the agent has headroom: >=4 CPUs and >=6 GiB available memory (Node + Maven + pip peak together).
                    boolean parallelOk = params.PARALLEL_BUILDS
                    if (parallelOk && isUnix()) {
                        def cpus = capture('nproc') as int
                        def availMb = capture("awk '/MemAvailable/ {print int(\$2/1024)}' /proc/meminfo") as int
                        parallelOk = cpus >= 4 && availMb >= 6144
                        echo "Agent resources: ${cpus} CPUs, ${availMb} MiB available -> ${parallelOk ? 'parallel' : 'sequential'} builds."
                    }
                    if (parallelOk) {
                        builds.failFast = true
                        parallel builds
                    } else {
                        builds.each { name, body -> body() }
                    }
                }
            }
        }

        stage('Integration Tests') {
            when { allOf { expression { params.RUN_INTEGRATION_TESTS }; expression { env.DOCKER_AVAILABLE == 'true' } } }
            options { timeout(time: 30, unit: 'MINUTES') }
            steps {
                script {
                    try {
                        ci('integration-tests.sh')
                    } finally {
                        junit testResults: 'server/target/surefire-reports/*PipelineTest*.xml, .ci/reports/api-integration-junit.xml', allowEmptyResults: true
                    }
                }
            }
        }

        stage('Unavailable Stages') {
            when { expression { env.DOCKER_AVAILABLE != 'true' || !isUnix() } }
            steps {
                script {
                    def skipped = []
                    if (env.DOCKER_AVAILABLE != 'true') {
                        skipped += ['Integration Tests', 'Optional Services', 'Docker Packaging', 'Smoke Test', 'End-to-End Tests']
                    }
                    if (!isUnix()) { skipped += ['Security & Dependencies (Bash scanner)'] }
                    def reason = env.DOCKER_AVAILABLE != 'true' ? 'no usable Docker daemon / Compose v2 on this node' : 'Bash-only stage on a Windows node'
                    echo "UNAVAILABLE on node '${env.NODE_NAME}' (${reason}): ${skipped.unique().join(', ')}. Run with AGENT_LABEL=linux-docker for the complete pipeline."
                    currentBuild.description = "Skipped: ${skipped.unique().join(', ')}"
                    if (env.DOCKER_AVAILABLE != 'true' && (params.ENABLE_KAFKA || params.ENABLE_RABBITMQ || params.ENABLE_ADVANCED_INSIGHTS || params.RUN_E2E_TESTS)) {
                        error "Container-dependent options were requested (Kafka/RabbitMQ/Insights services or E2E) but node '${env.NODE_NAME}' has no usable Docker. Use AGENT_LABEL=linux-docker."
                    }
                }
            }
        }

        stage('Optional Services') {
            when { allOf { expression { params.ENABLE_KAFKA || params.ENABLE_RABBITMQ || params.ENABLE_ADVANCED_INSIGHTS }; expression { env.DOCKER_AVAILABLE == 'true' } } }
            options { timeout(time: 30, unit: 'MINUTES') }
            steps {
                script {
                    try {
                        ci('optional-services.sh')
                    } finally {
                        junit testResults: '.ci/reports/api-optional-junit.xml', allowEmptyResults: true
                    }
                }
            }
        }

        stage('Security & Dependencies') {
            // The scanner is a Bash script; Windows agents report it as unavailable (see the "Unavailable Stages" stage).
            when { expression { isUnix() } }
            options { timeout(time: 25, unit: 'MINUTES') }
            steps {
                script {
                    ci('security-scan.sh')
                    if (readFile('.ci/reports/security-summary.txt').contains('coverage is INCOMPLETE')) {
                        unstable('Security scanner coverage is incomplete; see the archived security summary.')
                    }
                }
            }
        }

        stage('Docker Packaging') {
            when { expression { env.DOCKER_AVAILABLE == 'true' } }
            options { timeout(time: 20, unit: 'MINUTES') }
            // No credentials and no registry push here: images stay on the agent and are removed in cleanup.
            steps { script { ci('docker-package.sh') } }
        }

        stage('Smoke Test') {
            when { expression { env.DOCKER_AVAILABLE == 'true' } }
            options { timeout(time: 20, unit: 'MINUTES') }
            steps {
                script {
                    try {
                        ci('smoke-test.sh')
                    } finally {
                        junit testResults: '.ci/reports/api-smoke-junit.xml', allowEmptyResults: true
                    }
                }
            }
        }

        stage('End-to-End Tests') {
            when { allOf { expression { params.RUN_E2E_TESTS }; expression { env.DOCKER_AVAILABLE == 'true' } } }
            options { timeout(time: 30, unit: 'MINUTES') }
            steps { script { ci('e2e-tests.sh') } }
        }

        stage('Deploy to AWS') {
            // Disabled by default; approved branches only; never for pull requests.
            when { allOf { expression { params.DEPLOY_TO_AWS }; expression { env.IS_TRUSTED == 'true' }; expression { isUnix() } } }
            options { timeout(time: 45, unit: 'MINUTES') }
            steps {
                script {
                    timeout(time: 15, unit: 'MINUTES') {
                        input message: "Deploy image tag ${env.IMAGE_TAG} (commit ${env.GIT_SHORT}) to AWS?", ok: 'Deploy'
                    }
                    // Credentials are bound only here, after trust and approval checks, and are masked in the log.
                    withCredentials([usernamePassword(credentialsId: 'yall-aws-deploy',
                                                      usernameVariable: 'AWS_ACCESS_KEY_ID',
                                                      passwordVariable: 'AWS_SECRET_ACCESS_KEY')]) {
                        ci('deploy-aws.sh')
                    }
                }
            }
        }
    }

    post {
        always {
            script {
                archiveArtifacts artifacts: '.ci/reports/**, .ci/*.log', allowEmptyArchive: true
                // Remove this build's containers, networks, volumes and images, even after failures (Docker nodes only).
                if (isUnix() && env.CI_PROJECT) {
                    try { ci('cleanup.sh', 'cleanup') } catch (e) { echo "WARNING: cleanup reported a problem: ${e.message}" }
                }
            }
        }
        success { echo "Build ${env.BUILD_NUMBER} (${env.GIT_SHORT}) succeeded." }
        failure { echo "Build ${env.BUILD_NUMBER} FAILED. Start at the first red stage; the first '[ci] ERROR' line names the cause." }
        unstable { echo 'Build is UNSTABLE: check the published test results.' }
    }
}
