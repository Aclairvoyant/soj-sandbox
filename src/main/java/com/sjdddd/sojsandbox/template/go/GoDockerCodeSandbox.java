package com.sjdddd.sojsandbox.template.go;

import com.sjdddd.sojsandbox.docker.DockerExecutionEngine;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Hardened ephemeral Docker-isolated Go sandbox (static build inside container + read-only execution).
 */
@Component
public class GoDockerCodeSandbox extends GoCodeSandboxTemplate {

    private static final String DEFAULT_GO_IMAGE = "golang:1.23-alpine";

    @Resource
    private DockerExecutionEngine dockerExecutionEngine;

    @Override
    public ExecuteMessage compileFile(File userCodeFile) {
        return dockerExecutionEngine.compileInContainer(
                "go",
                resolveImage(),
                userCodeFile.getParentFile(),
                List.of("go", "build", "-o", "/app/Main", "/app/Main.go"),
                Map.of(
                        "CGO_ENABLED", "0",
                        "GOCACHE", "/tmp/go-cache",
                        "GOPATH", "/tmp/go",
                        "TMPDIR", "/tmp",
                        "HOME", "/tmp"
                )
        );
    }

    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList) {
        return runFile(userCodeFile, inputList, null);
    }
    @Override
    public List<ExecuteMessage> runFile(File userCodeFile, List<String> inputList, com.sjdddd.sojsandbox.model.ExecuteCodeRequest request) {
        return dockerExecutionEngine.runInContainer(
                "go",
                resolveImage(),
                userCodeFile.getParentFile(),
                List.of("/app/Main"),
                inputList,
                Map.of(), request
        );
    }

    private String resolveImage() {
        return sandboxProperties != null && sandboxProperties.getDocker() != null
                ? sandboxProperties.getDocker().getGoImage()
                : DEFAULT_GO_IMAGE;
    }
}
