package com.sjdddd.sojsandbox.template.c;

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
 * C code sandbox template.
 */
@Slf4j
public abstract class CCodeSandboxTemplate extends CommonCodeSandboxTemplate {

    private static final String GLOBAL_CODE_DIR_NAME = "tmpCodeC";
    private static final String GLOBAL_C_FILE_NAME = "Main.c";

    private static final Pattern DANGEROUS_PATTERN = Pattern.compile(
            "\\b(system|popen|fork|vfork|execv|execl|execve|execvp|fopen|unlink|socket)\\s*\\("
    );

    @Override
    protected String getGlobalCodeDirName() {
        return GLOBAL_CODE_DIR_NAME;
    }

    @Override
    protected String getSourceFileName() {
        return GLOBAL_C_FILE_NAME;
    }

    @Override
    protected Pattern getDangerousCodePattern() {
        return DANGEROUS_PATTERN;
    }

    @Override
    public ExecuteMessage compileFile(File userCodeFile) {
        String executableFilePath = userCodeFile.getAbsolutePath().replace(".c", "");
        List<String> cmd = List.of(
                "gcc", "-fno-asm", "-Wall", "-O2", "-std=c11",
                "-o", executableFilePath, userCodeFile.getAbsolutePath(), "-lm"
        );
        return ProcessUtils.executeCommand(cmd, userCodeFile.getParentFile(), null, getTimeoutMs(), getMaxOutputBytes());
    }

    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList) {
        String executableFilePath = userCodeFile.getAbsolutePath().replace(".c", "");
        File workDir = userCodeFile.getParentFile();
        List<ExecuteMessage> results = new ArrayList<>(inputList.size());
        for (String input : inputList) {
            ExecuteMessage message = ProcessUtils.executeCommand(
                    List.of(executableFilePath), workDir, input, getTimeoutMs(), getMaxOutputBytes());
            results.add(message);
            if (StrUtil.isNotBlank(message.getErrorMessage())) break;
        }
        return results;
    }
}
