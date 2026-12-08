package com.sjdddd.sojsandbox.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Strongly-typed configuration for the SOJ code sandbox.
 */
@Data
@ConfigurationProperties(prefix = "sandbox")
public class SandboxProperties {

    /**
     * Execution mode: "docker" (recommended for production) or "native" (local development).
     */
    private String mode = "docker";
    private int maxConcurrentTasks = 50;

    /**
     * HTTP header carrying the shared secret token.
     */
    private String authHeader = "X-Sandbox-Auth";

    /**
     * Shared secret required on all code execution endpoints.
     */
    private String authSecret = "soj-dev-secret-change-in-prod";

    /**
     * Maximum execution time per test case in milliseconds.
     */
    private long timeoutMs = 15_000L;

    /**
     * Maximum bytes captured from stdout/stderr per execution to prevent OOM DoS.
     */
    private int maxOutputBytes = 65_536;

    /**
     * Base working directory for ephemeral code files.
     * In Docker-out-of-Docker deployments, set to an absolute path mounted from the host
     * (e.g. "/var/lib/soj-sandbox/work") and configure docker.hostWorkDir accordingly.
     */
    private String workDir = "tmpCode";

    private Docker docker = new Docker();

    @Data
    public static class Docker {
        /**
         * Host-side directory mapped to sandbox.work-dir when soj-sandbox itself runs inside Docker
         * and spawns sibling judge containers via /var/run/docker.sock (Docker-out-of-Docker).
         * Leave empty when running soj-sandbox directly on the host.
         */
        private String hostWorkDir = "";

        private long maxMemoryLimitBytes = 1024L * 1024 * 1024;
        private long memoryLimitBytes = 256L * 1024 * 1024;
        private long compileMemoryLimitBytes = 512L * 1024 * 1024;
        private long compileTimeoutMs = 30_000L;
        private long cpuCount = 1L;
        private long pidsLimit = 64L;
        private long compilePidsLimit = 128L;
        private boolean networkDisabled = true;

        private String javaImage = "eclipse-temurin:25-jdk-alpine";
        private String cppImage = "gcc:14-bookworm";
        private String cImage = "gcc:14-bookworm";
        private String pythonImage = "python:3.12-alpine";
        private String goImage = "golang:1.23-alpine";
    }
}
