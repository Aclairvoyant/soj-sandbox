package com.sjdddd.sojsandbox.template.python3;

import com.sjdddd.sojsandbox.docker.DockerExecutionEngine;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Hardened ephemeral Docker-isolated Python 3 sandbox (-I isolated mode, -B no bytecode writes).
 */
@Component
public class Python3DockerCodeSandbox extends Python3CodeSandboxTemplate {

    private static final String DEFAULT_PYTHON_IMAGE = "python:3.12-alpine";

    @Resource
    private DockerExecutionEngine dockerExecutionEngine;

    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList) {
        return runFile(userCodeFile, inputList, null);
    }
    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList, com.sjdddd.sojsandbox.model.ExecuteCodeRequest request) {
        return dockerExecutionEngine.runInContainer(
                "python",
                resolveImage(),
                userCodeFile.getParentFile(),
                List.of("python3", "-I", "-B", "/app/Main.py"),
                inputList,
                Map.of("PYTHONUNBUFFERED", "1", "PYTHONDONTWRITEBYTECODE", "1"), request
        );
    }

    private String resolveImage() {
        return sandboxProperties != null && sandboxProperties.getDocker() != null
                ? sandboxProperties.getDocker().getPythonImage()
                : DEFAULT_PYTHON_IMAGE;
    }
}
