package com.sjdddd.sojsandbox.template.java;

import com.sjdddd.sojsandbox.model.ExecuteMessage;
import com.sjdddd.sojsandbox.template.CommonCodeSandboxTemplate;
import com.sjdddd.sojsandbox.utils.ProcessUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import cn.hutool.core.util.StrUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Java code sandbox template (Java 25 compatible; no removed SecurityManager).
 */
@Slf4j
public abstract class JavaCodeSandboxTemplate extends CommonCodeSandboxTemplate {

    private static final String GLOBAL_CODE_DIR_NAME = "tmpCodeJava";
    private static final String GLOBAL_JAVA_CLASS_NAME = "Main.java";

    private static final Pattern DANGEROUS_PATTERN = Pattern.compile(
            "\\b(ProcessBuilder|Runtime\\.getRuntime|System\\.exit|java\\.lang\\.reflect|java\\.nio\\.file\\.Files|java\\.net\\.Socket|java\\.net\\.ServerSocket|java\\.net\\.URL|javax\\.script)\\b"
    );

    @Override
    protected String getGlobalCodeDirName() {
        return GLOBAL_CODE_DIR_NAME;
    }

    @Override
    protected String getSourceFileName() {
        return GLOBAL_JAVA_CLASS_NAME;
    }

    @Override
    protected Pattern getDangerousCodePattern() {
        return DANGEROUS_PATTERN;
    }

    @Override
    public ExecuteMessage compileFile(File userCodeFile) {
        List<String> cmd = List.of("javac", "-encoding", "UTF-8", userCodeFile.getAbsolutePath());
        return ProcessUtils.executeCommand(cmd, userCodeFile.getParentFile(), null, getTimeoutMs(), getMaxOutputBytes());
    }

    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList) {
        File workDir = userCodeFile.getParentFile();
        String userCodeParentPath = workDir.getAbsolutePath();
        List<ExecuteMessage> executeMessageList = new ArrayList<>(inputList.size());

        List<String> runCmd = List.of(
                "java",
                "-Xmx256m",
                "-Dfile.encoding=UTF-8",
                "-cp",
                userCodeParentPath,
                "Main"
        );

        for (String input : inputList) {
            ExecuteMessage message = ProcessUtils.executeCommand(
                    runCmd, workDir, input, getTimeoutMs(), getMaxOutputBytes());
            executeMessageList.add(message);
            if (StrUtil.isNotBlank(message.getErrorMessage())) break;
        }
        return executeMessageList;
    }
}
