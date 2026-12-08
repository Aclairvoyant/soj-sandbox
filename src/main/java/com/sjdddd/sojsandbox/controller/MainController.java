package com.sjdddd.sojsandbox.controller;

import com.sjdddd.sojsandbox.CodeSandBox;
import com.sjdddd.sojsandbox.config.SandboxProperties;
import com.sjdddd.sojsandbox.model.ExecuteCodeRequest;
import com.sjdddd.sojsandbox.model.ExecuteCodeResponse;
import com.sjdddd.sojsandbox.model.JudgeInfo;
import com.sjdddd.sojsandbox.model.enums.JudgeInfoMessageEnum;
import com.sjdddd.sojsandbox.model.enums.QuestionSubmitStatusEnum;
import com.sjdddd.sojsandbox.monitor.NodeMonitorService;
import com.sjdddd.sojsandbox.template.c.CDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.c.CNativeCodeSandbox;
import com.sjdddd.sojsandbox.template.cpp.CppDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.cpp.CppNativeCodeSandbox;
import com.sjdddd.sojsandbox.template.go.GoDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.go.GoNativeCodeSandbox;
import com.sjdddd.sojsandbox.template.java.JavaDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.java.JavaNativeCodeSandbox;
import com.sjdddd.sojsandbox.template.python3.Python3DockerCodeSandbox;
import com.sjdddd.sojsandbox.template.python3.Python3Native3CodeSandbox;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Authenticated code execution controller for both direct and distributed judge invocations.
 */
@RestController
@Slf4j
public class MainController {

    private static final String LEGACY_AUTH_HEADER = "auth";

    @Resource
    private SandboxProperties sandboxProperties;

    @Resource
    private JavaNativeCodeSandbox javaNativeCodeSandbox;

    @Resource
    private JavaDockerCodeSandbox javaDockerCodeSandbox;

    @Resource
    private Python3Native3CodeSandbox python3Native3CodeSandbox;

    @Resource
    private Python3DockerCodeSandbox python3DockerCodeSandbox;

    @Resource
    private CppNativeCodeSandbox cppNativeCodeSandbox;

    @Resource
    private CppDockerCodeSandbox cppDockerCodeSandbox;

    @Resource
    private CNativeCodeSandbox cNativeCodeSandbox;

    @Resource
    private CDockerCodeSandbox cDockerCodeSandbox;

    @Resource
    private GoNativeCodeSandbox goNativeCodeSandbox;

    @Resource
    private GoDockerCodeSandbox goDockerCodeSandbox;

    @Resource
    private NodeMonitorService nodeMonitorService;

    private volatile java.util.concurrent.Semaphore executionPermits;

    @jakarta.annotation.PostConstruct
    public void initializePermits() {
        executionPermits = new java.util.concurrent.Semaphore(Math.max(1, sandboxProperties.getMaxConcurrentTasks()));
    }
    private java.util.concurrent.Semaphore permits() {
        if (executionPermits == null) synchronized (this) { if (executionPermits == null) initializePermits(); }
        return executionPermits;
    }

    @GetMapping({"/health", "/api/judge/health"})
    public String health() {
        return "ok";
    }

    @PostMapping("/executeCode")
    public ExecuteCodeResponse executeCode(
            @RequestBody ExecuteCodeRequest executeCodeRequest,
            HttpServletRequest request
    ) {
        verifyAuth(request);
        return executeInternal(executeCodeRequest, "direct");
    }

    @PostMapping("/api/judge/execute")
    public ExecuteCodeResponse apiExecuteCode(
            @RequestBody ExecuteCodeRequest executeCodeRequest,
            HttpServletRequest request
    ) {
        verifyAuth(request);
        log.debug("Received distributed judge request: language={}, nodeId={}",
                executeCodeRequest != null ? executeCodeRequest.getLanguage() : "unknown",
                request.getHeader("X-Node-Id"));
        return executeInternal(executeCodeRequest, "distributed");
    }

    private void verifyAuth(HttpServletRequest request) {
        String expectedSecret = sandboxProperties.getAuthSecret();
        String provided = request.getHeader(sandboxProperties.getAuthHeader());
        if (provided == null) {
            provided = request.getHeader(LEGACY_AUTH_HEADER);
        }
        if (provided == null || expectedSecret == null
                || !MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8),
                expectedSecret.getBytes(StandardCharsets.UTF_8))) {
            log.warn("Rejected unauthorized sandbox execution attempt from {}", request.getRemoteAddr());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "权限不足");
        }
    }

    private ExecuteCodeResponse executeInternal(ExecuteCodeRequest request, String source) {
        if (request == null || request.getLanguage() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "参数错误");
        }

        CodeSandBox sandbox = resolveSandbox(request.getLanguage().trim().toLowerCase(Locale.ROOT));
        if (!permits().tryAcquire()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "判题节点已满载");
        long start = System.nanoTime();
        int activeTasks = nodeMonitorService.incrementActiveTasks();
        nodeMonitorService.incrementTotalTasks();

        try {
            String language = request.getLanguage().trim().toLowerCase(Locale.ROOT);

            log.debug("Executing code [source={}, mode={}, language={}, activeTasks={}]",
                    source, sandboxProperties.getMode(), language, activeTasks);

            ExecuteCodeResponse response = sandbox.executeCode(request);
            if (response != null && response.getJudgeInfo() != null && !JudgeInfoMessageEnum.SYSTEM_ERROR.getValue().equals(response.getJudgeInfo().getMessage())) {
                nodeMonitorService.incrementSuccessTasks();
            } else {
                nodeMonitorService.incrementFailedTasks();
            }
            return response;
        } catch (ResponseStatusException e) {
            nodeMonitorService.incrementFailedTasks();
            throw e;
        } catch (Exception e) {
            nodeMonitorService.incrementFailedTasks();
            log.error("Unexpected error executing code [source={}]", source, e);
            return ExecuteCodeResponse.builder()
                    .status(QuestionSubmitStatusEnum.FAIL.getValue())
                    .message("沙箱内部异常: " + e.getMessage())
                    .judgeInfo(new JudgeInfo(JudgeInfoMessageEnum.SYSTEM_ERROR.getValue(), 0L, 0L))
                    .build();
        } finally {
            nodeMonitorService.recordResponseTime(Math.max(1, (System.nanoTime() - start) / 1_000_000));
            nodeMonitorService.decrementActiveTasks();
            permits().release();
        }
    }

    CodeSandBox resolveSandbox(String language) {
        boolean dockerMode = "docker".equalsIgnoreCase(sandboxProperties.getMode());
        return switch (language) {
            case "java" -> dockerMode ? javaDockerCodeSandbox : javaNativeCodeSandbox;
            case "python", "python3" -> dockerMode ? python3DockerCodeSandbox : python3Native3CodeSandbox;
            case "cpp", "c++" -> dockerMode ? cppDockerCodeSandbox : cppNativeCodeSandbox;
            case "c" -> dockerMode ? cDockerCodeSandbox : cNativeCodeSandbox;
            case "go", "golang" -> dockerMode ? goDockerCodeSandbox : goNativeCodeSandbox;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的语言: " + language);
        };
    }
}
