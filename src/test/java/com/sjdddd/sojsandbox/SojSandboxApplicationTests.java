package com.sjdddd.sojsandbox;

import com.sjdddd.sojsandbox.model.ExecuteCodeRequest;
import com.sjdddd.sojsandbox.model.ExecuteCodeResponse;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import com.sjdddd.sojsandbox.model.enums.JudgeInfoMessageEnum;
import com.sjdddd.sojsandbox.model.enums.QuestionSubmitStatusEnum;
import com.sjdddd.sojsandbox.template.java.JavaNativeCodeSandbox;
import com.sjdddd.sojsandbox.template.python3.Python3Native3CodeSandbox;
import com.sjdddd.sojsandbox.utils.ProcessUtils;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SojSandboxApplicationTests {

    @Test
    void javaNativeSandboxRunsAndCleansUpTempDir() {
        JavaNativeCodeSandbox sandbox = new JavaNativeCodeSandbox();
        String code = """
                import java.util.Scanner;
                public class Main {
                    public static void main(String[] args) {
                        Scanner sc = new Scanner(System.in);
                        int a = sc.nextInt();
                        int b = sc.nextInt();
                        System.out.println(a + b);
                    }
                }
                """;
        ExecuteCodeRequest request = ExecuteCodeRequest.builder()
                .language("java")
                .code(code)
                .inputList(List.of("1 2", "10 25"))
                .build();

        ExecuteCodeResponse response = sandbox.executeCode(request);
        assertEquals(QuestionSubmitStatusEnum.SUCCESS.getValue(), response.getStatus());
        assertEquals(List.of("3", "35"), response.getOutputList());
        assertNotNull(response.getJudgeInfo());
        assertTrue(response.getJudgeInfo().getTime() > 0, "Wall-clock execution time must be measured (> 0 ms)");

        File tmpJavaDir = new File(System.getProperty("user.dir"), "tmpCodeJava");
        String[] remaining = tmpJavaDir.exists() ? tmpJavaDir.list() : new String[0];
        assertEquals(0, remaining != null ? remaining.length : 0, "Temp code directory must be empty after execution");
    }

    @Test
    void javaCompileErrorStillCleansUpTempDir() {
        JavaNativeCodeSandbox sandbox = new JavaNativeCodeSandbox();
        ExecuteCodeRequest request = ExecuteCodeRequest.builder()
                .language("java")
                .code("public class Main { broken syntax")
                .inputList(List.of("1 2"))
                .build();

        ExecuteCodeResponse response = sandbox.executeCode(request);
        assertEquals(QuestionSubmitStatusEnum.FAIL.getValue(), response.getStatus());
        assertEquals(JudgeInfoMessageEnum.COMPILE_ERROR.getValue(), response.getJudgeInfo().getMessage());

        File tmpJavaDir = new File(System.getProperty("user.dir"), "tmpCodeJava");
        String[] remaining = tmpJavaDir.exists() ? tmpJavaDir.list() : new String[0];
        assertEquals(0, remaining != null ? remaining.length : 0, "Temp code directory must be cleaned even on compile error");
    }

    @Test
    void pythonDangerousImportIsBlockedWhileNormalIdentifiersPass() {
        Python3Native3CodeSandbox sandbox = new Python3Native3CodeSandbox();
        ExecuteCodeResponse blocked = sandbox.executeCode(ExecuteCodeRequest.builder()
                .language("python")
                .code("import os\nprint(os.listdir('.'))")
                .inputList(List.of(""))
                .build());
        assertEquals(QuestionSubmitStatusEnum.FAIL.getValue(), blocked.getStatus());
        assertEquals(JudgeInfoMessageEnum.DANGEROUS_OPERATION.getValue(), blocked.getJudgeInfo().getMessage());

        ExecuteCodeResponse allowed = sandbox.executeCode(ExecuteCodeRequest.builder()
                .language("python")
                .code("pos = int(input())\nprint(pos * 2)")
                .inputList(List.of("21"))
                .build());
        assertEquals(QuestionSubmitStatusEnum.SUCCESS.getValue(), allowed.getStatus());
        assertEquals(List.of("42"), allowed.getOutputList());
    }

    @Test
    void processUtilsHandlesLargeOutputWithoutDeadlockAndEnforcesTimeout() {
        ExecuteMessage capped = ProcessUtils.executeCommand(
                List.of("python3", "-c", "print('A' * 100000)"),
                null,
                null,
                5000L,
                4096
        );
        assertEquals(JudgeInfoMessageEnum.OUTPUT_LIMIT_EXCEEDED.getValue(), capped.getErrorMessage());
        assertTrue(capped.getMessage().length() <= 4096);

        ExecuteMessage timedOut = ProcessUtils.executeCommand(
                List.of("python3", "-c", "import time; time.sleep(5)"),
                null,
                null,
                300L,
                4096
        );
        assertEquals(JudgeInfoMessageEnum.TIME_LIMIT_EXCEEDED.getValue(), timedOut.getErrorMessage());
    }
}
