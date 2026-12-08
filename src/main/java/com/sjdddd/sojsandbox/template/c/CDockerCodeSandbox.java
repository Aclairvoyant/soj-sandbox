package com.sjdddd.sojsandbox.template.c;

import com.sjdddd.sojsandbox.docker.DockerExecutionEngine;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Hardened ephemeral Docker-isolated C sandbox (gcc compilation + read-only binary execution in Docker).
 */
@Component
public class CDockerCodeSandbox extends CCodeSandboxTemplate {

    private static final String DEFAULT_C_IMAGE = "gcc:14-bookworm";

    @Resource
    private DockerExecutionEngine dockerExecutionEngine;

    @Override
    public ExecuteMessage compileFile(File userCodeFile) {
        return dockerExecutionEngine.compileInContainer(
                "c",
                resolveImage(),
                userCodeFile.getParentFile(),
                List.of("gcc", "-fno-asm", "-Wall", "-O2", "-std=c11", "-o", "/app/Main", "/app/Main.c", "-lm"),
                Map.of()
        );
    }

    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList) {
        return runFile(userCodeFile, inputList, null);
    }
    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList, com.sjdddd.sojsandbox.model.ExecuteCodeRequest request) {
        return dockerExecutionEngine.runInContainer(
                "c",
                resolveImage(),
                userCodeFile.getParentFile(),
                List.of("/app/Main"),
                inputList,
                Map.of(), request
        );
    }

    private String resolveImage() {
        return sandboxProperties != null && sandboxProperties.getDocker() != null
                ? sandboxProperties.getDocker().getCImage()
                : DEFAULT_C_IMAGE;
    }
}
