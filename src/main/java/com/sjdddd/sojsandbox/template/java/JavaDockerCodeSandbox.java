package com.sjdddd.sojsandbox.template.java;

import com.sjdddd.sojsandbox.docker.DockerExecutionEngine;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Hardened ephemeral Docker-isolated Java sandbox (both javac compile and java execution run in Docker).
 */
@Component
public class JavaDockerCodeSandbox extends JavaCodeSandboxTemplate {

    private static final String DEFAULT_JAVA_IMAGE = "eclipse-temurin:25-jdk-alpine";

    @Resource
    private DockerExecutionEngine dockerExecutionEngine;

    @Override
    public ExecuteMessage compileFile(File userCodeFile) {
        return dockerExecutionEngine.compileInContainer(
                "java",
                resolveImage(),
                userCodeFile.getParentFile(),
                List.of("javac", "-encoding", "UTF-8", "/app/Main.java"),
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
                "java",
                resolveImage(),
                userCodeFile.getParentFile(),
                List.of("java", "-XX:MaxRAMPercentage=70.0", "-Dfile.encoding=UTF-8", "-cp", "/app", "Main"),
                inputList,
                Map.of(), request
        );
    }

    private String resolveImage() {
        return sandboxProperties != null && sandboxProperties.getDocker() != null
                ? sandboxProperties.getDocker().getJavaImage()
                : DEFAULT_JAVA_IMAGE;
    }
}
