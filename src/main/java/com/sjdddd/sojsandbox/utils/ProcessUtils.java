package com.sjdddd.sojsandbox.utils;

import com.sjdddd.sojsandbox.model.ExecuteMessage;
import com.sjdddd.sojsandbox.model.enums.JudgeInfoMessageEnum;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process execution utility using Java 25 virtual threads for non-blocking stream draining,
 * accurate nanosecond wall-clock timing, output capping, and reliable timeout cleanup.
 */
@Slf4j
public final class ProcessUtils {

    private static final int DEFAULT_MAX_OUTPUT_BYTES = 65_536;
    private static final long DEFAULT_TIMEOUT_MS = 15_000L;

    private ProcessUtils() {
    }

    public static ExecuteMessage executeCommand(List<String> command, File workDir, String stdin) {
        return executeCommand(command, workDir, stdin, DEFAULT_TIMEOUT_MS, DEFAULT_MAX_OUTPUT_BYTES);
    }

    /**
     * Executes a command via ProcessBuilder with concurrent stdout/stderr/stdin handling,
     * eliminating >64 KB pipe deadlocks and shell-injection hazards.
     */
    public static ExecuteMessage executeCommand(
            List<String> command,
            File workDir,
            String stdin,
            long timeoutMs,
            int maxOutputBytes
    ) {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (workDir != null) {
            pb.directory(workDir);
        }

        long startNanos = System.nanoTime();
        Process process = null;
        try {
            process = pb.start();
            Process started = process;

            ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
            ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();
            AtomicBoolean stdoutTruncated = new AtomicBoolean(false);
            AtomicBoolean stderrTruncated = new AtomicBoolean(false);

            Thread stdoutThread = Thread.ofVirtual().name("sandbox-stdout").start(() ->
                    drainStream(started.getInputStream(), stdoutBuf, maxOutputBytes, stdoutTruncated));
            Thread stderrThread = Thread.ofVirtual().name("sandbox-stderr").start(() ->
                    drainStream(started.getErrorStream(), stderrBuf, maxOutputBytes, stderrTruncated));
            Thread stdinThread = Thread.ofVirtual().name("sandbox-stdin").start(() ->
                    writeStdin(started.getOutputStream(), stdin));

            boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            long elapsedMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);

            if (!finished) {
                destroyProcessTree(process);
                joinQuietly(stdoutThread, 200);
                joinQuietly(stderrThread, 200);
                joinQuietly(stdinThread, 200);
                return ExecuteMessage.builder()
                        .exitValue(-1)
                        .message("Time Limit Exceeded")
                        .errorMessage(JudgeInfoMessageEnum.TIME_LIMIT_EXCEEDED.getValue())
                        .time(timeoutMs)
                        .memory(0L)
                        .build();
            }

            joinQuietly(stdinThread, 500);
            joinQuietly(stdoutThread, 1000);
            joinQuietly(stderrThread, 1000);

            int exitCode = process.exitValue();
            String stdout = stripTrailingNewline(stdoutBuf.toString(StandardCharsets.UTF_8));
            String stderr = stripTrailingNewline(stderrBuf.toString(StandardCharsets.UTF_8));

            if (stdoutTruncated.get()) {
                return ExecuteMessage.builder()
                        .exitValue(exitCode)
                        .message(stdout)
                        .errorMessage(JudgeInfoMessageEnum.OUTPUT_LIMIT_EXCEEDED.getValue())
                        .time(elapsedMs)
                        .memory(0L)
                        .build();
            }

            return ExecuteMessage.builder()
                    .exitValue(exitCode)
                    .message(stdout)
                    .errorMessage(exitCode == 0 ? null : (stderr.isEmpty() ? stdout : stderr))
                    .time(elapsedMs)
                    .memory(0L)
                    .build();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            return ExecuteMessage.builder()
                    .exitValue(-1)
                    .message("Execution interrupted")
                    .errorMessage(JudgeInfoMessageEnum.SYSTEM_ERROR.getValue())
                    .time((System.nanoTime() - startNanos) / 1_000_000L)
                    .memory(0L)
                    .build();
        } catch (IOException e) {
            log.error("Failed to execute process {}: {}", command, e.getMessage());
            destroyProcessTree(process);
            return ExecuteMessage.builder()
                    .exitValue(-1)
                    .message(e.getMessage())
                    .errorMessage(JudgeInfoMessageEnum.SYSTEM_ERROR.getValue())
                    .time((System.nanoTime() - startNanos) / 1_000_000L)
                    .memory(0L)
                    .build();
        }
    }

    private static void drainStream(InputStream in, ByteArrayOutputStream out, int maxBytes, AtomicBoolean truncated) {
        byte[] buffer = new byte[4096];
        int total = 0;
        try (InputStream stream = in) {
            int read;
            while ((read = stream.read(buffer)) != -1) {
                if (total < maxBytes) {
                    int toWrite = Math.min(read, maxBytes - total);
                    out.write(buffer, 0, toWrite);
                    total += toWrite;
                    if (toWrite < read) {
                        truncated.set(true);
                    }
                } else {
                    truncated.set(true);
                }
            }
        } catch (IOException ignored) {
            // Stream closed when process exits or is forcibly terminated
        }
    }

    private static void writeStdin(OutputStream out, String stdin) {
        try (OutputStream stream = out) {
            if (stdin != null && !stdin.isEmpty()) {
                stream.write(stdin.getBytes(StandardCharsets.UTF_8));
                stream.flush();
            }
        } catch (IOException ignored) {
            // Child process may exit before consuming stdin
        }
    }

    private static void destroyProcessTree(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (Exception ignored) {
            // Best-effort cleanup
        }
        process.destroyForcibly();
    }

    private static void joinQuietly(Thread thread, long timeoutMs) {
        try {
            thread.join(timeoutMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String stripTrailingNewline(String text) {
        if (text == null) {
            return "";
        }
        int end = text.length();
        while (end > 0 && (text.charAt(end - 1) == '\n' || text.charAt(end - 1) == '\r')) {
            end--;
        }
        return text.substring(0, end);
    }
}
