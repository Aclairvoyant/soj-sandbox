package com.sjdddd.sojsandbox.controller;

import com.sjdddd.sojsandbox.config.SandboxProperties;
import com.sjdddd.sojsandbox.model.ExecuteCodeRequest;
import com.sjdddd.sojsandbox.model.ExecuteCodeResponse;
import com.sjdddd.sojsandbox.model.enums.QuestionSubmitStatusEnum;
import com.sjdddd.sojsandbox.monitor.NodeMonitorService;
import com.sjdddd.sojsandbox.template.c.CDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.c.CNativeCodeSandbox;
import com.sjdddd.sojsandbox.template.cpp.CppDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.cpp.CppNativeCodeSandbox;
import com.sjdddd.sojsandbox.template.go.GoDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.go.GoNativeCodeSandbox;
import com.sjdddd.sojsandbox.template.java.JavaDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.java.JavaNativeCodeSandbox;
import com.sjdddd.sojsandbox.template.python3.Python3DockerCodeSandbox;
import com.sjdddd.sojsandbox.template.python3.Python3Native3CodeSandbox;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MainControllerAuthTest {

    private MainController controller;
    private SandboxProperties props;

    @BeforeEach
    void setUp() {
        controller = new MainController();
        props = new SandboxProperties();
        props.setMode("native");
        props.setAuthHeader("X-Sandbox-Auth");
        props.setAuthSecret("test-secret-123");

        ReflectionTestUtils.setField(controller, "sandboxProperties", props);
        ReflectionTestUtils.setField(controller, "javaNativeCodeSandbox", new JavaNativeCodeSandbox());
        ReflectionTestUtils.setField(controller, "javaDockerCodeSandbox", new JavaDockerCodeSandbox());
        ReflectionTestUtils.setField(controller, "python3Native3CodeSandbox", new Python3Native3CodeSandbox());
        ReflectionTestUtils.setField(controller, "python3DockerCodeSandbox", new Python3DockerCodeSandbox());
        ReflectionTestUtils.setField(controller, "cppNativeCodeSandbox", new CppNativeCodeSandbox());
        ReflectionTestUtils.setField(controller, "cppDockerCodeSandbox", new CppDockerCodeSandbox());
        ReflectionTestUtils.setField(controller, "cNativeCodeSandbox", new CNativeCodeSandbox());
        ReflectionTestUtils.setField(controller, "cDockerCodeSandbox", new CDockerCodeSandbox());
        ReflectionTestUtils.setField(controller, "goNativeCodeSandbox", new GoNativeCodeSandbox());
        ReflectionTestUtils.setField(controller, "goDockerCodeSandbox", new GoDockerCodeSandbox());
        ReflectionTestUtils.setField(controller, "nodeMonitorService", new NodeMonitorService());
    }

    @Test
    void distributedEndpointRejectsUnauthenticatedRequests() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        ExecuteCodeRequest payload = ExecuteCodeRequest.builder()
                .language("python")
                .code("print(1)")
                .inputList(List.of(""))
                .build();

        ResponseStatusException ex1 = assertThrows(ResponseStatusException.class,
                () -> controller.apiExecuteCode(payload, req));
        assertEquals(403, ex1.getStatusCode().value());

        ResponseStatusException ex2 = assertThrows(ResponseStatusException.class,
                () -> controller.executeCode(payload, req));
        assertEquals(403, ex2.getStatusCode().value());
    }

    @Test
    void distributedEndpointExecutesWithValidSecret() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-Sandbox-Auth", "test-secret-123");
        ExecuteCodeRequest payload = ExecuteCodeRequest.builder()
                .language("python")
                .code("a, b = map(int, input().split())\nprint(a + b)")
                .inputList(List.of("7 8"))
                .build();

        ExecuteCodeResponse res = controller.apiExecuteCode(payload, req);
        assertEquals(QuestionSubmitStatusEnum.SUCCESS.getValue(), res.getStatus());
        assertEquals(List.of("15"), res.getOutputList());
    }

    @Test
    void dockerModeRoutesAllFiveLanguagesToDockerSandboxes() {
        props.setMode("docker");
        assertInstanceOf(JavaDockerCodeSandbox.class, controller.resolveSandbox("java"));
        assertInstanceOf(CppDockerCodeSandbox.class, controller.resolveSandbox("cpp"));
        assertInstanceOf(CppDockerCodeSandbox.class, controller.resolveSandbox("c++"));
        assertInstanceOf(CDockerCodeSandbox.class, controller.resolveSandbox("c"));
        assertInstanceOf(Python3DockerCodeSandbox.class, controller.resolveSandbox("python"));
        assertInstanceOf(Python3DockerCodeSandbox.class, controller.resolveSandbox("python3"));
        assertInstanceOf(GoDockerCodeSandbox.class, controller.resolveSandbox("go"));
        assertInstanceOf(GoDockerCodeSandbox.class, controller.resolveSandbox("golang"));

        props.setMode("native");
        assertInstanceOf(JavaNativeCodeSandbox.class, controller.resolveSandbox("java"));
        assertInstanceOf(CppNativeCodeSandbox.class, controller.resolveSandbox("cpp"));
        assertInstanceOf(CNativeCodeSandbox.class, controller.resolveSandbox("c"));
        assertInstanceOf(Python3Native3CodeSandbox.class, controller.resolveSandbox("python3"));
        assertInstanceOf(GoNativeCodeSandbox.class, controller.resolveSandbox("go"));
    }
}
