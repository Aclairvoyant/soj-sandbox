package com.sjdddd.sojsandbox.docker;

import cn.hutool.core.util.StrUtil;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.ExecCreateCmd;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.PullImageResultCallback;
import com.github.dockerjava.api.command.StatsCmd;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Image;
import com.github.dockerjava.api.model.Statistics;
import com.github.dockerjava.api.model.StreamType;
import com.github.dockerjava.api.model.Volume;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import com.sjdddd.sojsandbox.config.SandboxProperties;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import com.sjdddd.sojsandbox.model.enums.JudgeInfoMessageEnum;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Unified hardened Docker execution engine shared by all language sandboxes (Java, C, C++, Python 3, Go).
 *
 * Security & observability guarantees:
 * 1. Both compilation and execution run inside ephemeral containers (network disabled, read-only rootfs,
 *    CAP_DROP ALL, no-new-privileges, CPU/RAM/Swap/PID limits) and are force-removed in finally.
 * 2. Execution containers mount /app as READ-ONLY so user programs cannot tamper with artifacts.
 * 3. Peak memory combines Docker stats sampling with Linux cgroup memory.peak / memory.max_usage_in_bytes
 *    so even sub-10ms C/C++/Go runs report accurate KB usage; exit code 137 / OOMKilled maps to MLE.
 * 4. Supports Docker-out-of-Docker (DooD) path mapping via sandbox.work-dir -> sandbox.docker.host-work-dir.
 */
@Component
@Slf4j
public class DockerExecutionEngine {

    private static final String CONTAINER_WORK_DIR = "/app";
    private static final int EXIT_CODE_OOM_KILLED = 137;
    private static final long DEFAULT_TIMEOUT_MS = 15_000L;
    private static final int DEFAULT_MAX_OUTPUT_BYTES = 65_536;

    @Autowired(required = false)
    private SandboxProperties sandboxProperties;

    private final ConcurrentHashMap<String, Object> imageLocks = new ConcurrentHashMap<>();
    private volatile DockerClient sharedClient;
    private final Set<String> activeContainers = ConcurrentHashMap.newKeySet();

    /**
     * Compiles user source code inside a short-lived hardened container.
     * /app is mounted RW only for compilation; /tmp uses bounded tmpfs for compiler intermediates.
     */
    public ExecuteMessage compileInContainer(
            String languageTag,
            String imageName,
            File workDir,
            List<String> compileCmd,
            Map<String, String> envVars
    ) {
        SandboxProperties props = effectiveProperties();
        SandboxProperties.Docker dockerCfg = props.getDocker();
        long compileTimeoutMs = dockerCfg.getCompileTimeoutMs() > 0 ? dockerCfg.getCompileTimeoutMs() : 30_000L;
        int maxOutputBytes = props.getMaxOutputBytes() > 0 ? props.getMaxOutputBytes() : DEFAULT_MAX_OUTPUT_BYTES;

        String containerId = null;
        try {
            DockerClient dockerClient = createDockerClient();
            ensureImagePresent(dockerClient, imageName);

            String hostBindPath = resolveHostBindPath(workDir);
            HostConfig hostConfig = buildCompileHostConfig(hostBindPath, dockerCfg);

            workDir.setWritable(true, false);
            CreateContainerCmd createCmd = dockerClient.createContainerCmd(imageName)
                    .withName("soj-compile-" + languageTag + "-" + UUID.randomUUID())
                    .withHostConfig(hostConfig)
                    .withNetworkDisabled(dockerCfg.isNetworkDisabled())
                    .withUser("65534:65534")
                    .withLabels(Map.of("soj.sandbox", "true"))
                    .withWorkingDir(CONTAINER_WORK_DIR)
                    .withCmd("sleep", "infinity");

            List<String> envList = toEnvList(envVars);
            if (!envList.isEmpty()) {
                createCmd.withEnv(envList);
            }

            CreateContainerResponse container = createCmd.exec();
            containerId = container.getId();
            activeContainers.add(containerId);
            dockerClient.startContainerCmd(containerId).exec();

            return execInContainer(dockerClient, containerId, compileCmd, null, compileTimeoutMs, maxOutputBytes, envList, false);
        } catch (Exception e) {
            log.error("Docker compile failed [lang={}, image={}]", languageTag, imageName, e);
            throw new IllegalStateException("Docker 编译环境不可用", e);
        } finally {
            if (containerId != null) {
                cleanupContainer(containerId);
            }
        }
    }

    /**
     * Runs compiled binary or interpreted script against all test inputs inside separate hardened ephemeral containers
     * with READ-ONLY /app bind mount, accurate peak memory tracking, and guaranteed cleanup.
     */
    public List<ExecuteMessage> runInContainer(
            String languageTag,
            String imageName,
            File workDir,
            List<String> runCmd,
            List<String> inputList,
            Map<String, String> envVars
    ) {
        return runInContainer(languageTag, imageName, workDir, runCmd, inputList, envVars, null);
    }

    public List<ExecuteMessage> runInContainer(String languageTag, String imageName, File workDir,
            List<String> runCmd, List<String> inputList, Map<String, String> envVars,
            com.sjdddd.sojsandbox.model.ExecuteCodeRequest request) {
        SandboxProperties props = effectiveProperties();
        SandboxProperties.Docker dockerCfg = props.getDocker();
        long timeoutMs = props.getTimeoutMs() > 0 ? props.getTimeoutMs() : DEFAULT_TIMEOUT_MS;
        if (request != null && request.getTimeLimit() != null && request.getTimeLimit() > 0) {
            timeoutMs = Math.min(timeoutMs, request.getTimeLimit() + 2000L);
        }
        long memoryBytes = dockerCfg.getMemoryLimitBytes();
        if (request != null && request.getMemoryLimit() != null && request.getMemoryLimit() > 0) {
            memoryBytes = Math.min(dockerCfg.getMaxMemoryLimitBytes(), Math.multiplyExact(request.getMemoryLimit(), 1024L));
        }
        int maxOutputBytes = props.getMaxOutputBytes() > 0 ? props.getMaxOutputBytes() : DEFAULT_MAX_OUTPUT_BYTES;
        List<String> inputs = inputList != null ? inputList : Collections.singletonList("");
        List<ExecuteMessage> results = new ArrayList<>(inputs.size());
        try {
            DockerClient client = createDockerClient();
            ensureImagePresent(client, imageName);
            for (String input : inputs) {
                String containerId = null;
                Path stdinFile = null;
                try {
                    // File redirection supplies a real EOF; HTTP exec stdin cannot reliably half-close.
                    stdinFile = java.nio.file.Files.createTempFile(workDir.toPath(), ".soj-stdin-", ".txt");
                    java.nio.file.Files.writeString(stdinFile, input != null ? input : "", StandardCharsets.UTF_8);
                    stdinFile.toFile().setReadable(true, false);
                    List<String> actualCmd = new ArrayList<>(List.of("sh", "-c", "exec \"$@\" < /app/" + stdinFile.getFileName(), "soj-stdin"));
                    actualCmd.addAll(runCmd);
                    HostConfig host = buildRunHostConfig(resolveHostBindPath(workDir), dockerCfg)
                            .withMemory(memoryBytes).withMemorySwap(memoryBytes);
                    var cmd = client.createContainerCmd(imageName)
                            .withName("soj-run-" + languageTag + "-" + UUID.randomUUID())
                            .withHostConfig(host).withNetworkDisabled(dockerCfg.isNetworkDisabled())
                            .withUser("65534:65534").withLabels(Map.of("soj.sandbox", "true"))
                            .withWorkingDir(CONTAINER_WORK_DIR).withCmd("sleep", "infinity");
                    List<String> env = toEnvList(envVars);
                    if (!env.isEmpty()) cmd.withEnv(env);
                    containerId = cmd.exec().getId();
                    activeContainers.add(containerId);
                    client.startContainerCmd(containerId).exec();
                    ExecuteMessage result = execInContainer(client, containerId, actualCmd, null, timeoutMs, maxOutputBytes, env, true);
                    results.add(result);
                    if (StrUtil.isNotBlank(result.getErrorMessage())) break;
                } finally {
                    if (containerId != null) cleanupContainer(containerId);
                    if (stdinFile != null) java.nio.file.Files.deleteIfExists(stdinFile);
                }
            }
            return results;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.error("Docker sandbox execution failed [lang={}, image={}]", languageTag, imageName, e);
            return List.of(ExecuteMessage.builder().exitValue(-1).message(e.getMessage())
                    .errorMessage(JudgeInfoMessageEnum.SYSTEM_ERROR.getValue()).time(0L).memory(0L).build());
        }
    }

    /**
     * Builds hardened HostConfig for compilation: RW /app bind, read-only rootfs, bounded /tmp tmpfs,
     * dropped capabilities, no-new-privileges, memory/CPU/PID limits.
     */
    public HostConfig buildCompileHostConfig(String hostBindPath, SandboxProperties.Docker dockerCfg) {
        long compileMemory = dockerCfg.getCompileMemoryLimitBytes() > 0
                ? dockerCfg.getCompileMemoryLimitBytes()
                : Math.max(dockerCfg.getMemoryLimitBytes(), 512L * 1024 * 1024);
        long compilePids = dockerCfg.getCompilePidsLimit() > 0 ? dockerCfg.getCompilePidsLimit() : 128L;
        return HostConfig.newHostConfig()
                .withMemory(compileMemory)
                .withMemorySwap(compileMemory)
                .withNanoCPUs(Math.max(1L, dockerCfg.getCpuCount()) * 1_000_000_000L)
                .withPidsLimit(compilePids)
                .withAutoRemove(true)
                .withReadonlyRootfs(true)
                .withCapDrop(Capability.ALL)
                .withSecurityOpts(List.of("no-new-privileges:true"))
                .withTmpFs(Map.of("/tmp", "rw,nosuid,nodev,size=128m"))
                .withBinds(new Bind(hostBindPath, new Volume(CONTAINER_WORK_DIR), AccessMode.rw));
    }

    /**
     * Builds hardened HostConfig for execution: RO /app bind, read-only rootfs, noexec /tmp tmpfs,
     * dropped capabilities, no-new-privileges, strict memory/Swap/CPU/PID limits.
     */
    public HostConfig buildRunHostConfig(String hostBindPath, SandboxProperties.Docker dockerCfg) {
        long memoryLimit = dockerCfg.getMemoryLimitBytes() > 0
                ? dockerCfg.getMemoryLimitBytes()
                : 256L * 1024 * 1024;
        long pidsLimit = dockerCfg.getPidsLimit() > 0 ? dockerCfg.getPidsLimit() : 64L;
        return HostConfig.newHostConfig()
                .withMemory(memoryLimit)
                .withMemorySwap(memoryLimit)
                .withNanoCPUs(Math.max(1L, dockerCfg.getCpuCount()) * 1_000_000_000L)
                .withPidsLimit(pidsLimit)
                .withAutoRemove(true)
                .withReadonlyRootfs(true)
                .withCapDrop(Capability.ALL)
                .withSecurityOpts(List.of("no-new-privileges:true"))
                .withTmpFs(Map.of("/tmp", "rw,noexec,nosuid,nodev,size=16m"))
                .withBinds(new Bind(hostBindPath, new Volume(CONTAINER_WORK_DIR), AccessMode.ro));
    }

    /**
     * Translates a container-local working directory into the corresponding host path for Docker bind mounts
     * when running in Docker-out-of-Docker (DooD) mode.
     */
    public String resolveHostBindPath(File containerDir) {
        String localAbs = containerDir.getAbsolutePath();
        SandboxProperties props = effectiveProperties();
        String hostWorkDir = props.getDocker() != null ? props.getDocker().getHostWorkDir() : null;
        if (StrUtil.isBlank(hostWorkDir)) {
            return localAbs;
        }

        String configuredWorkDir = StrUtil.blankToDefault(props.getWorkDir(), "tmpCode");
        Path containerBase = Paths.get(configuredWorkDir).toAbsolutePath().normalize();
        Path targetPath = containerDir.toPath().toAbsolutePath().normalize();

        if (targetPath.startsWith(containerBase)) {
            Path relative = containerBase.relativize(targetPath);
            String hostBase = hostWorkDir.endsWith("/") && hostWorkDir.length() > 1
                    ? hostWorkDir.substring(0, hostWorkDir.length() - 1)
                    : hostWorkDir;
            String relStr = relative.toString().replace('\\', '/');
            return relStr.isEmpty() ? hostBase : hostBase + "/" + relStr;
        }

        log.warn("Work directory {} is outside configured sandbox.work-dir {}; using raw path for bind mount",
                targetPath, containerBase);
        return localAbs;
    }

    private ExecuteMessage execInContainer(
            DockerClient dockerClient,
            String containerId,
            List<String> cmd,
            String input,
            long timeoutMs,
            int maxOutputBytes,
            List<String> envList,
            boolean trackMemory
    ) throws InterruptedException {
        ExecCreateCmd execCreateCmd = dockerClient.execCreateCmd(containerId)
                .withCmd(cmd.toArray(String[]::new))
                .withAttachStdin(input != null)
                .withAttachStdout(true)
                .withAttachStderr(true);
        if (envList != null && !envList.isEmpty()) {
            execCreateCmd.withEnv(envList);
        }
        ExecCreateCmdResponse execCreate = execCreateCmd.exec();

        AtomicLong maxMemoryBytes = new AtomicLong(0L);
        StatsCmd statsCmd = null;
        ResultCallback.Adapter<Statistics> statsCallback = null;
        if (trackMemory) {
            statsCmd = dockerClient.statsCmd(containerId);
            statsCallback = new ResultCallback.Adapter<>() {
                @Override
                public void onNext(Statistics stats) {
                    if (stats != null && stats.getMemoryStats() != null) {
                        Long usage = stats.getMemoryStats().getUsage();
                        Long maxUsage = stats.getMemoryStats().getMaxUsage();
                        if (usage != null) {
                            maxMemoryBytes.accumulateAndGet(usage, Math::max);
                        }
                        if (maxUsage != null) {
                            maxMemoryBytes.accumulateAndGet(maxUsage, Math::max);
                        }
                    }
                }
            };
            statsCmd.exec(statsCallback);
        }

        ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();
        AtomicBoolean completed = new AtomicBoolean(false);
        AtomicBoolean outputExceeded = new AtomicBoolean(false);

        ResultCallback.Adapter<Frame> execCallback = new ResultCallback.Adapter<>() {
            @Override
            public void onNext(Frame frame) {
                byte[] payload = frame.getPayload();
                if (payload == null) {
                    return;
                }
                if (stdoutBuf.size() + stderrBuf.size() + payload.length > maxOutputBytes) {
                    outputExceeded.set(true);
                    try { dockerClient.killContainerCmd(containerId).exec(); } catch (Exception ignored) {}
                    try { close(); } catch (Exception ignored) {}
                    return;
                }
                if (StreamType.STDERR.equals(frame.getStreamType())) {
                    if (stderrBuf.size() < maxOutputBytes) {
                        stderrBuf.write(payload, 0, Math.min(payload.length, maxOutputBytes - stderrBuf.size()));
                    }
                } else {
                    if (stdoutBuf.size() < maxOutputBytes) {
                        int writable = Math.min(payload.length, maxOutputBytes - stdoutBuf.size());
                        stdoutBuf.write(payload, 0, writable);
                        if (writable < payload.length) {
                            outputExceeded.set(true);
                        }
                    } else {
                        outputExceeded.set(true);
                    }
                }
            }

            @Override
            public void onComplete() {
                completed.set(true);
                super.onComplete();
            }
        };

        long startNanos = System.nanoTime();
        try {
            var startCmd = dockerClient.execStartCmd(execCreate.getId());
            if (input != null) {
                byte[] stdinBytes = input.getBytes(StandardCharsets.UTF_8);
                startCmd.withStdIn(new ByteArrayInputStream(stdinBytes));
            }
            boolean finished = startCmd
                    .exec(execCallback)
                    .awaitCompletion(timeoutMs, TimeUnit.MILLISECONDS);
            long elapsedMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);

            long memoryKb = maxMemoryBytes.get() / 1024L;
            if (outputExceeded.get()) {
                return ExecuteMessage.builder().exitValue(-1).message(stdoutBuf.toString(StandardCharsets.UTF_8))
                        .errorMessage(JudgeInfoMessageEnum.OUTPUT_LIMIT_EXCEEDED.getValue()).time(elapsedMs).memory(memoryKb).build();
            }
            if (!finished || !completed.get()) {
                return ExecuteMessage.builder().exitValue(-1).message("Time Limit Exceeded")
                        .errorMessage(JudgeInfoMessageEnum.TIME_LIMIT_EXCEEDED.getValue()).time(timeoutMs).memory(memoryKb).build();
            }
            if (trackMemory) maxMemoryBytes.accumulateAndGet(readCgroupPeakMemoryBytes(dockerClient, containerId), Math::max);
            memoryKb = maxMemoryBytes.get() / 1024L;

            Long exitCodeLong = dockerClient.inspectExecCmd(execCreate.getId()).exec().getExitCodeLong();
            if (exitCodeLong == null) throw new IllegalStateException("Docker 未提供进程退出码");
            int exitCode = exitCodeLong.intValue();
            String stdout = stdoutBuf.toString(StandardCharsets.UTF_8).stripTrailing();
            String stderr = stderrBuf.toString(StandardCharsets.UTF_8).stripTrailing();

            if (trackMemory && isOomKilled(dockerClient, containerId, exitCode)) {
                return ExecuteMessage.builder()
                        .exitValue(exitCode)
                        .message("Memory Limit Exceeded")
                        .errorMessage(JudgeInfoMessageEnum.MEMORY_LIMIT_EXCEEDED.getValue())
                        .time(elapsedMs)
                        .memory(memoryKb)
                        .build();
            }

            if (outputExceeded.get()) {
                return ExecuteMessage.builder()
                        .exitValue(exitCode)
                        .message(stdout)
                        .errorMessage(JudgeInfoMessageEnum.OUTPUT_LIMIT_EXCEEDED.getValue())
                        .time(elapsedMs)
                        .memory(memoryKb)
                        .build();
            }

            return ExecuteMessage.builder()
                    .exitValue(exitCode)
                    .message(stdout)
                    .errorMessage(exitCode == 0 ? null : (stderr.isEmpty() ? JudgeInfoMessageEnum.RUNTIME_ERROR.getValue() : stderr))
                    .time(elapsedMs)
                    .memory(memoryKb)
                    .build();
        } finally {
            closeQuietly(execCallback);
            closeQuietly(statsCallback);
            closeQuietly(statsCmd);
        }
    }

    /**
     * Reads exact kernel-recorded peak memory usage from cgroup v2 (memory.peak) or cgroup v1
     * (memory.max_usage_in_bytes), solving the ~1s docker stats sampling blind spot for fast C/C++/Go runs.
     */
    long readCgroupPeakMemoryBytes(DockerClient dockerClient, String containerId) {
        try {
            ExecCreateCmdResponse probe = dockerClient.execCreateCmd(containerId)
                    .withCmd("sh", "-c",
                            "cat /sys/fs/cgroup/memory.peak 2>/dev/null " +
                                    "|| cat /sys/fs/cgroup/memory/memory.max_usage_in_bytes 2>/dev/null " +
                                    "|| cat /sys/fs/cgroup/memory.current 2>/dev/null || echo 0")
                    .withAttachStdout(true)
                    .withAttachStderr(false)
                    .exec();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (var callback = new ResultCallback.Adapter<Frame>() {
                        @Override
                        public void onNext(Frame frame) {
                            if (frame.getPayload() != null) {
                                out.write(frame.getPayload(), 0, frame.getPayload().length);
                            }
                        }
                    }) {
                dockerClient.execStartCmd(probe.getId()).exec(callback).awaitCompletion(2, TimeUnit.SECONDS);
            }

            String raw = out.toString(StandardCharsets.UTF_8).trim();
            if (raw.isEmpty()) {
                return 0L;
            }
            String firstToken = raw.split("\\s+")[0];
            return Long.parseLong(firstToken);
        } catch (Exception e) {
            log.debug("Unable to probe cgroup peak memory for container {}: {}", containerId, e.getMessage());
            return 0L;
        }
    }

    private boolean isOomKilled(DockerClient dockerClient, String containerId, int exitCode) {
        if (exitCode == EXIT_CODE_OOM_KILLED) {
            return true;
        }
        try {
            InspectContainerResponse inspect = dockerClient.inspectContainerCmd(containerId).exec();
            if (inspect != null && inspect.getState() != null && Boolean.TRUE.equals(inspect.getState().getOOMKilled())) {
                return true;
            }
        } catch (Exception ignored) {
            // Best-effort inspect
        }
        return false;
    }

    protected synchronized DockerClient createDockerClient() {
        if (sharedClient != null) return sharedClient;
        DefaultDockerClientConfig clientConfig = DefaultDockerClientConfig.createDefaultConfigBuilder().build();
        ApacheDockerHttpClient httpClient = new ApacheDockerHttpClient.Builder()
                .dockerHost(clientConfig.getDockerHost())
                .sslConfig(clientConfig.getSSLConfig())
                .maxConnections(32)
                .connectionTimeout(Duration.ofSeconds(10))
                .responseTimeout(Duration.ofSeconds(60))
                .build();
        sharedClient = DockerClientImpl.getInstance(clientConfig, httpClient);
        return sharedClient;
    }

    protected void ensureImagePresent(DockerClient client, String imageName) throws InterruptedException {
        synchronized (imageLocks.computeIfAbsent(imageName, k -> new Object())) {
            // Re-inspect each time: externally pruned images must be pulled again.
            List<Image> images = client.listImagesCmd().withImageNameFilter(imageName).exec();
            if (images != null && !images.isEmpty()) return;
            try (var callback = new PullImageResultCallback()) {
                if (!client.pullImageCmd(imageName).exec(callback).awaitCompletion(180, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("镜像拉取超时: " + imageName);
                }
            } catch (java.io.IOException e) { throw new IllegalStateException("关闭镜像拉取连接失败", e); }
        }
    }

    protected void cleanupContainer(String containerId) {
        try {
            createDockerClient().removeContainerCmd(containerId).withForce(true).exec();
        } catch (com.github.dockerjava.api.exception.NotFoundException ignored) {
            // AutoRemove already removed it.
        } catch (Exception e) {
            log.warn("Failed to remove sandbox container {}: {}", containerId, e.getMessage());
        } finally { activeContainers.remove(containerId); }
    }

    @org.springframework.scheduling.annotation.Scheduled(initialDelay = 5000, fixedDelay = 300000)
    public void cleanupOrphans() {
        if (!"docker".equalsIgnoreCase(effectiveProperties().getMode())) return;
        try {
            var client = createDockerClient();
            for (var c : client.listContainersCmd().withShowAll(true).withLabelFilter(Map.of("soj.sandbox", "true")).exec()) {
                if (!activeContainers.contains(c.getId()) && c.getCreated() < System.currentTimeMillis() / 1000 - 900) cleanupContainer(c.getId());
            }
        } catch (Exception e) { log.warn("沙箱孤儿容器清理失败: {}", e.getMessage()); }
    }

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        for (String id : List.copyOf(activeContainers)) cleanupContainer(id);
        closeQuietly(sharedClient);
    }

    private SandboxProperties effectiveProperties() {
        return sandboxProperties != null ? sandboxProperties : new SandboxProperties();
    }

    private List<String> toEnvList(Map<String, String> envVars) {
        if (envVars == null || envVars.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>(envVars.size());
        envVars.forEach((k, v) -> list.add(k + "=" + v));
        return list;
    }

    private void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Best-effort close
            }
        }
    }
}
