package com.sjdddd.sojsandbox.template;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.StrUtil;
import com.sjdddd.sojsandbox.CodeSandBox;
import com.sjdddd.sojsandbox.config.SandboxProperties;
import com.sjdddd.sojsandbox.model.ExecuteCodeRequest;
import com.sjdddd.sojsandbox.model.ExecuteCodeResponse;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import com.sjdddd.sojsandbox.model.JudgeInfo;
import com.sjdddd.sojsandbox.model.enums.JudgeInfoMessageEnum;
import com.sjdddd.sojsandbox.model.enums.QuestionSubmitStatusEnum;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Base template for all code sandbox implementations.
 * Guarantees isolated temp directories and try/finally cleanup on every path (including compile errors).
 */
@Slf4j
public abstract class CommonCodeSandboxTemplate implements CodeSandBox {

    protected static final long DEFAULT_TIMEOUT_MS = 15_000L;
    protected static final int DEFAULT_MAX_OUTPUT_BYTES = 65_536;

    @Autowired(required = false)
    protected SandboxProperties sandboxProperties;

    protected long getTimeoutMs() {
        return sandboxProperties != null && sandboxProperties.getTimeoutMs() > 0
                ? sandboxProperties.getTimeoutMs()
                : DEFAULT_TIMEOUT_MS;
    }

    protected int getMaxOutputBytes() {
        return sandboxProperties != null && sandboxProperties.getMaxOutputBytes() > 0
                ? sandboxProperties.getMaxOutputBytes()
                : DEFAULT_MAX_OUTPUT_BYTES;
    }

    protected abstract String getGlobalCodeDirName();

    protected abstract String getSourceFileName();

    protected Pattern getDangerousCodePattern() {
        return null;
    }

    /**
     * Optional compile step; interpreted languages return null.
     */
    protected ExecuteMessage compileFile(File userCodeFile) {
        return null;
    }

    /**
     * Executes compiled or interpreted code against each test input.
     */
    protected abstract List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList);

    protected List<ExecuteMessage> runFile(File file, List<String> inputs, ExecuteCodeRequest request) {
        return runFile(file, inputs);
    }

    @Override
    public ExecuteCodeResponse executeCode(ExecuteCodeRequest executeCodeRequest) {
        if (executeCodeRequest == null || StrUtil.isBlank(executeCodeRequest.getCode())) {
            return ExecuteCodeResponse.builder()
                    .status(QuestionSubmitStatusEnum.FAIL.getValue())
                    .message("代码不能为空")
                    .judgeInfo(new JudgeInfo(JudgeInfoMessageEnum.COMPILE_ERROR.getValue(), 0L, 0L))
                    .build();
        }

        List<String> inputList = executeCodeRequest.getInputList() != null
                ? executeCodeRequest.getInputList()
                : Collections.singletonList("");
        String code = executeCodeRequest.getCode();

        Pattern dangerousPattern = getDangerousCodePattern();
        if (dangerousPattern != null) {
            Matcher matcher = dangerousPattern.matcher(code);
            if (matcher.find()) {
                log.warn("Rejected submission containing prohibited pattern: {}", matcher.group());
                return ExecuteCodeResponse.builder()
                        .status(QuestionSubmitStatusEnum.FAIL.getValue())
                        .message("包含禁止的系统调用或关键字: " + matcher.group())
                        .judgeInfo(new JudgeInfo(JudgeInfoMessageEnum.DANGEROUS_OPERATION.getValue(), 0L, 0L))
                        .build();
            }
        }

        File userCodeFile = saveCodeToFile(code, getGlobalCodeDirName(), getSourceFileName());
        try {
            ExecuteMessage compileMessage;
            try {
                compileMessage = compileFile(userCodeFile);
            } catch (RuntimeException infrastructureFailure) {
                log.error("Compile infrastructure unavailable", infrastructureFailure);
                return ExecuteCodeResponse.builder()
                        .status(QuestionSubmitStatusEnum.FAIL.getValue())
                        .message("编译环境不可用")
                        .judgeInfo(new JudgeInfo(JudgeInfoMessageEnum.SYSTEM_ERROR.getValue(), 0L, 0L))
                        .build();
            }
            if (compileMessage != null && compileMessage.getExitValue() != null && compileMessage.getExitValue() != 0) {
                String compileDetails = StrUtil.blankToDefault(
                        compileMessage.getErrorMessage(),
                        StrUtil.blankToDefault(compileMessage.getMessage(), JudgeInfoMessageEnum.COMPILE_ERROR.getText())
                );
                return ExecuteCodeResponse.builder()
                        .status(QuestionSubmitStatusEnum.FAIL.getValue())
                        .message(compileDetails)
                        .judgeInfo(new JudgeInfo(JudgeInfoMessageEnum.COMPILE_ERROR.getValue(), 0L, compileMessage.getTime()))
                        .build();
            }

            List<ExecuteMessage> executeMessageList = runFile(userCodeFile, inputList, executeCodeRequest);
            return getOutputResponse(executeMessageList);
        } finally {
            if (!deleteFile(userCodeFile)) {
                log.error("Failed to delete temporary sandbox directory for {}", userCodeFile.getAbsolutePath());
            }
        }
    }

    public File saveCodeToFile(String code, String globalCodePath, String fileName) {
        Path baseDir = resolveBaseWorkDir();
        Path globalCodePathName = baseDir.resolve(globalCodePath);
        if (!FileUtil.exist(globalCodePathName.toFile())) {
            FileUtil.mkdir(globalCodePathName.toFile());
        }
        Path userCodeParentPath = globalCodePathName.resolve(UUID.randomUUID().toString());
        Path userCodePath = userCodeParentPath.resolve(fileName);
        return FileUtil.writeString(code, userCodePath.toFile(), StandardCharsets.UTF_8);
    }

    protected Path resolveBaseWorkDir() {
        if (sandboxProperties != null && StrUtil.isNotBlank(sandboxProperties.getWorkDir())) {
            Path configured = Path.of(sandboxProperties.getWorkDir());
            if (configured.isAbsolute()) {
                return configured.normalize();
            }
            return Path.of(System.getProperty("user.dir")).resolve(configured).normalize();
        }
        return Path.of(System.getProperty("user.dir")).normalize();
    }

    public ExecuteCodeResponse getOutputResponse(List<ExecuteMessage> executeMessageList) {
        ExecuteCodeResponse response = new ExecuteCodeResponse();
        if (executeMessageList == null) {
            response.setStatus(QuestionSubmitStatusEnum.FAIL.getValue());
            response.setMessage("沙箱执行异常");
            response.setJudgeInfo(new JudgeInfo(JudgeInfoMessageEnum.SYSTEM_ERROR.getValue(), 0L, 0L));
            return response;
        }

        List<String> outputList = new ArrayList<>(executeMessageList.size());
        long maxTime = 0L;
        long maxMemory = 0L;

        for (ExecuteMessage executeMessage : executeMessageList) {
            Long time = executeMessage.getTime();
            if (time != null) {
                maxTime = Math.max(maxTime, time);
            }
            Long memory = executeMessage.getMemory();
            if (memory != null) {
                maxMemory = Math.max(maxMemory, memory);
            }

            String errorMessage = executeMessage.getErrorMessage();
            if (StrUtil.isNotBlank(errorMessage)) {
                String judgeVerdict = resolveVerdict(errorMessage);
                response.setMessage(StrUtil.blankToDefault(errorMessage, executeMessage.getMessage()));
                response.setStatus(QuestionSubmitStatusEnum.FAIL.getValue());
                response.setJudgeInfo(new JudgeInfo(judgeVerdict, maxMemory, maxTime));
                return response;
            }
            outputList.add(executeMessage.getMessage() != null ? executeMessage.getMessage() : "");
        }

        response.setStatus(QuestionSubmitStatusEnum.SUCCESS.getValue());
        response.setMessage(QuestionSubmitStatusEnum.SUCCESS.getText());
        response.setOutputList(outputList);
        response.setJudgeInfo(new JudgeInfo(null, maxMemory, maxTime));
        return response;
    }

    private String resolveVerdict(String errorMessage) {
        JudgeInfoMessageEnum matched = JudgeInfoMessageEnum.getEnumByValue(errorMessage);
        if (matched != null) {
            return matched.getValue();
        }
        return JudgeInfoMessageEnum.RUNTIME_ERROR.getValue();
    }

    public boolean deleteFile(File userCodeFile) {
        if (userCodeFile != null && userCodeFile.getParentFile() != null) {
            String userCodeParentPath = userCodeFile.getParentFile().getAbsolutePath();
            boolean deleted = FileUtil.del(userCodeParentPath);
            if (deleted) {
                log.debug("Cleaned temporary sandbox dir: {}", userCodeParentPath);
            }
            return deleted;
        }
        return true;
    }
}
