package com.sjdddd.sojsandbox.template.go;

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
 * Go code sandbox template.
 */
@Slf4j
public abstract class GoCodeSandboxTemplate extends CommonCodeSandboxTemplate {

    private static final String GLOBAL_CODE_DIR_NAME = "tmpCodeGo";
    private static final String GLOBAL_GO_FILE_NAME = "Main.go";

    private static final Pattern DANGEROUS_PATTERN = Pattern.compile(
            "\"(os/exec|net/http|net|syscall|unsafe|plugin)\""
    );

    @Override
    protected String getGlobalCodeDirName() {
        return GLOBAL_CODE_DIR_NAME;
    }

    @Override
    protected String getSourceFileName() {
        return GLOBAL_GO_FILE_NAME;
    }

    @Override
    protected Pattern getDangerousCodePattern() {
        return DANGEROUS_PATTERN;
    }

    @Override
    public ExecuteMessage compileFile(File userCodeFile) {
        String executableFilePath = userCodeFile.getAbsolutePath().replace(".go", "");
        List<String> cmd = List.of("go", "build", "-o", executableFilePath, userCodeFile.getAbsolutePath(), "-lm");
        return ProcessUtils.executeCommand(cmd, userCodeFile.getParentFile(), null, getTimeoutMs(), getMaxOutputBytes());
    }

    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList) {
        String executableFilePath = userCodeFile.getAbsolutePath().replace(".go", "");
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
