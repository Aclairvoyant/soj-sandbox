package com.sjdddd.sojsandbox.template.python3;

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
 * Python 3 code sandbox template.
 */
@Slf4j
public abstract class Python3CodeSandboxTemplate extends CommonCodeSandboxTemplate {

    private static final String GLOBAL_CODE_DIR_NAME = "tmpCodePython";
    private static final String GLOBAL_PYTHON_FILE_NAME = "Main.py";

    private static final Pattern DANGEROUS_PATTERN = Pattern.compile(
            "\\b(import\\s+(os|subprocess|socket|shutil|ctypes|pty|fcntl|urllib|http|requests)|from\\s+(os|subprocess|socket|shutil|ctypes|urllib|http|requests)\\s+import|__import__|exec\\s*\\(|eval\\s*\\(|open\\s*\\()\\b"
    );

    @Override
    protected String getGlobalCodeDirName() {
        return GLOBAL_CODE_DIR_NAME;
    }

    @Override
    protected String getSourceFileName() {
        return GLOBAL_PYTHON_FILE_NAME;
    }

    @Override
    protected Pattern getDangerousCodePattern() {
        return DANGEROUS_PATTERN;
    }

    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList) {
        File workDir = userCodeFile.getParentFile();
        List<String> cmd = List.of("python3", "-I", userCodeFile.getAbsolutePath());
        List<ExecuteMessage> results = new ArrayList<>(inputList.size());
        for (String input : inputList) {
            ExecuteMessage message = ProcessUtils.executeCommand(cmd, workDir, input, getTimeoutMs(), getMaxOutputBytes());
            results.add(message);
            if (StrUtil.isNotBlank(message.getErrorMessage())) break;
        }
        return results;
    }
}
