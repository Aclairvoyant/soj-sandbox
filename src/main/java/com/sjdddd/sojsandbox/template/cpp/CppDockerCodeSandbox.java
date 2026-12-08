package com.sjdddd.sojsandbox.template.cpp;

import com.sjdddd.sojsandbox.docker.DockerExecutionEngine;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Hardened ephemeral Docker-isolated C++ sandbox (g++ compilation + read-only binary execution in Docker).
 */
@Component
public class CppDockerCodeSandbox extends CppCodeSandboxTemplate {

    private static final String DEFAULT_CPP_IMAGE = "gcc:14-bookworm";

    @Resource
    private DockerExecutionEngine dockerExecutionEngine;

    @Override
    public ExecuteMessage compileFile(File userCodeFile) {
        return dockerExecutionEngine.compileInContainer(
                "cpp",
                resolveImage(),
                userCodeFile.getParentFile(),
                List.of("g++", "-fno-asm", "-Wall", "-O2", "-std=c++17", "-o", "/app/Main", "/app/Main.cpp", "-lm"),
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
                "cpp",
                resolveImage(),
                userCodeFile.getParentFile(),
                List.of("/app/Main"),
                inputList,
                Map.of(), request
        );
    }

    private String resolveImage() {
        return sandboxProperties != null && sandboxProperties.getDocker() != null
                ? sandboxProperties.getDocker().getCppImage()
                : DEFAULT_CPP_IMAGE;
    }
}
