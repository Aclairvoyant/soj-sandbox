package com.sjdddd.sojsandbox.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.ExecCreateCmd;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.command.ExecStartCmd;
import com.github.dockerjava.api.command.InspectContainerCmd;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.InspectExecCmd;
import com.github.dockerjava.api.command.InspectExecResponse;
import com.github.dockerjava.api.command.ListImagesCmd;
import com.github.dockerjava.api.command.RemoveContainerCmd;
import com.github.dockerjava.api.command.StartContainerCmd;
import com.github.dockerjava.api.command.StatsCmd;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Image;
import com.github.dockerjava.api.model.StreamType;
import com.sjdddd.sojsandbox.config.SandboxProperties;
import com.sjdddd.sojsandbox.model.ExecuteCodeRequest;
import com.sjdddd.sojsandbox.model.ExecuteCodeResponse;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import com.sjdddd.sojsandbox.model.enums.JudgeInfoMessageEnum;
import com.sjdddd.sojsandbox.model.enums.QuestionSubmitStatusEnum;
import com.sjdddd.sojsandbox.template.c.CDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.cpp.CppDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.go.GoDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.java.JavaDockerCodeSandbox;
import com.sjdddd.sojsandbox.template.python3.Python3DockerCodeSandbox;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.Closeable;
import java.util.concurrent.TimeUnit;
import com.github.dockerjava.api.command.PullImageResultCallback;
import com.github.dockerjava.api.command.PullImageCmd;
import com.github.dockerjava.api.command.KillContainerCmd;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("统一 Docker 沙箱引擎与全语言容器隔离测试")
class DockerExecutionEngineTest {

    @Test
    void dockerOutageIsSystemErrorWhileCompilerDiagnosticsRemainCompileErrors() {
        var engine = spy(new DockerExecutionEngine());
        doThrow(new IllegalStateException("mock daemon unavailable")).when(engine).createDockerClient();
        var box = new CDockerCodeSandbox();
        ReflectionTestUtils.setField(box, "dockerExecutionEngine", engine);
        var req = ExecuteCodeRequest.builder().language("c").code("int main(void){}").inputList(List.of("")).build();
        assertEquals(JudgeInfoMessageEnum.SYSTEM_ERROR.getValue(), box.executeCode(req).getJudgeInfo().getMessage());
        doReturn(ExecuteMessage.builder().exitValue(1).errorMessage("expected semicolon").build()).when(engine)
                .compileInContainer(anyString(), anyString(), any(File.class), anyList(), anyMap());
        var compile = box.executeCode(req);
        assertEquals(JudgeInfoMessageEnum.COMPILE_ERROR.getValue(), compile.getJudgeInfo().getMessage());
        assertEquals("expected semicolon", compile.getMessage());
    }

    @Test
    @DisplayName("Docker-out-of-Docker 宿主机挂载路径映射正确处理绝对路径与尾部斜杠")
    void resolveHostBindPath_mapsContainerWorkDirToHostWorkDir() {
        SandboxProperties props = new SandboxProperties();
        props.setWorkDir("/var/lib/soj-sandbox/work");
        props.getDocker().setHostWorkDir("/srv/soj-work/node-1/");

        DockerExecutionEngine engine = new DockerExecutionEngine();
        ReflectionTestUtils.setField(engine, "sandboxProperties", props);

        File subDir = new File("/var/lib/soj-sandbox/work/tmpCodeCpp/uuid-123");
        assertEquals("/srv/soj-work/node-1/tmpCodeCpp/uuid-123", engine.resolveHostBindPath(subDir));

        // 未配置 hostWorkDir 时直接返回本机绝对路径
        props.getDocker().setHostWorkDir("");
        assertEquals(subDir.getAbsolutePath(), engine.resolveHostBindPath(subDir));
    }

    @Test
    @DisplayName("编译与运行容器安全基线：只读根文件系统、Drop ALL 权限、无 Swap、运行态 /app 只读")
    void hostConfigsEnforceStrictHardeningBaselines() {
        SandboxProperties props = new SandboxProperties();
        DockerExecutionEngine engine = new DockerExecutionEngine();
        ReflectionTestUtils.setField(engine, "sandboxProperties", props);

        HostConfig runCfg = engine.buildRunHostConfig("/tmp/work/case1", props.getDocker());
        assertEquals(Boolean.TRUE, runCfg.getReadonlyRootfs());
        assertEquals(props.getDocker().getMemoryLimitBytes(), runCfg.getMemory());
        assertEquals(props.getDocker().getMemoryLimitBytes(), runCfg.getMemorySwap());
        assertEquals(props.getDocker().getPidsLimit(), runCfg.getPidsLimit());
        assertEquals(1_000_000_000L, runCfg.getNanoCPUs());
        assertEquals(Boolean.TRUE, runCfg.getAutoRemove());
        assertArrayEquals(new Capability[]{Capability.ALL}, runCfg.getCapDrop());
        assertTrue(runCfg.getSecurityOpts().contains("no-new-privileges:true"));
        Bind runBind = runCfg.getBinds()[0];
        assertEquals(AccessMode.ro, runBind.getAccessMode());
        assertEquals("/app", runBind.getVolume().getPath());
        assertTrue(runCfg.getTmpFs().get("/tmp").contains("noexec"));

        HostConfig compileCfg = engine.buildCompileHostConfig("/tmp/work/case1", props.getDocker());
        assertEquals(Boolean.TRUE, compileCfg.getReadonlyRootfs());
        assertArrayEquals(new Capability[]{Capability.ALL}, compileCfg.getCapDrop());
        assertEquals(AccessMode.rw, compileCfg.getBinds()[0].getAccessMode());
    }

    @Test
    @DisplayName("运行容器精准采集 cgroup 峰值内存（KB）、识别 OOM (exit 137 -> MLE) 且保证 finally 删除容器")
    void runInContainer_tracksCgroupPeakMemoryDetectsOomAndCleansUp() throws Exception {
        DockerClient mockClient = mock(DockerClient.class);
        RemoveContainerCmd removeCmd = mock(RemoveContainerCmd.class);
        when(mockClient.removeContainerCmd("cid-1")).thenReturn(removeCmd);
        when(removeCmd.withForce(true)).thenReturn(removeCmd);

        // Mock image already present
        ListImagesCmd listImagesCmd = mock(ListImagesCmd.class);
        when(mockClient.listImagesCmd()).thenReturn(listImagesCmd);
        when(listImagesCmd.withImageNameFilter("gcc:14-bookworm")).thenReturn(listImagesCmd);
        when(listImagesCmd.exec()).thenReturn(List.of(mock(Image.class)));

        // Mock create & start container
        CreateContainerCmd createCmd = mock(CreateContainerCmd.class, RETURNS_SELF);
        CreateContainerResponse createRes = new CreateContainerResponse();
        createRes.setId("cid-1");
        when(mockClient.createContainerCmd("gcc:14-bookworm")).thenReturn(createCmd);
        when(createCmd.withName(anyString())).thenReturn(createCmd);
        when(createCmd.withHostConfig(any(HostConfig.class))).thenReturn(createCmd);
        when(createCmd.withNetworkDisabled(true)).thenReturn(createCmd);
        when(createCmd.withWorkingDir("/app")).thenReturn(createCmd);
        when(createCmd.withCmd(any(String[].class))).thenReturn(createCmd);
        when(createCmd.exec()).thenReturn(createRes);

        StartContainerCmd startCmd = mock(StartContainerCmd.class);
        when(mockClient.startContainerCmd("cid-1")).thenReturn(startCmd);

        // Mock statsCmd (simulating 0 stats frames arriving before a 3ms C++ run finishes!)
        StatsCmd statsCmd = mock(StatsCmd.class);
        when(mockClient.statsCmd("cid-1")).thenReturn(statsCmd);

        // Mock execCreate + execStart for 2 cases: Case 1 passes (exit 0), Case 2 OOM killed (exit 137)
        ExecCreateCmd execCreateCmd = mock(ExecCreateCmd.class);
        when(mockClient.execCreateCmd("cid-1")).thenReturn(execCreateCmd);
        when(execCreateCmd.withCmd(any(String[].class))).thenReturn(execCreateCmd);
        when(execCreateCmd.withAttachStdin(anyBoolean())).thenReturn(execCreateCmd);
        when(execCreateCmd.withAttachStdout(anyBoolean())).thenReturn(execCreateCmd);
        when(execCreateCmd.withAttachStderr(anyBoolean())).thenReturn(execCreateCmd);

        AtomicInteger execSeq = new AtomicInteger(0);
        when(execCreateCmd.exec()).thenAnswer(inv -> {
            ExecCreateCmdResponse r = mock(ExecCreateCmdResponse.class);
            when(r.getId()).thenReturn("exec-" + execSeq.incrementAndGet());
            return r;
        });

        // Case 1 stdout = "42\n"; Case 2 killed with exit 137
        ExecStartCmd execStart1 = mock(ExecStartCmd.class);
        when(mockClient.execStartCmd("exec-1")).thenReturn(execStart1);
        when(execStart1.withStdIn(any())).thenReturn(execStart1);
        when(execStart1.exec(any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            ResultCallback.Adapter<Frame> cb = inv.getArgument(0);
            cb.onNext(new Frame(StreamType.STDOUT, "42\n".getBytes(StandardCharsets.UTF_8)));
            cb.onComplete();
            return cb;
        });

        ExecStartCmd execStart2 = mock(ExecStartCmd.class);
        when(mockClient.execStartCmd("exec-2")).thenReturn(execStart2);
        when(execStart2.withStdIn(any())).thenReturn(execStart2);
        when(execStart2.exec(any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            ResultCallback.Adapter<Frame> cb = inv.getArgument(0);
            cb.onComplete();
            return cb;
        });

        InspectExecCmd inspect1 = mock(InspectExecCmd.class);
        InspectExecResponse inspectRes1 = mock(InspectExecResponse.class);
        when(inspectRes1.getExitCodeLong()).thenReturn(0L);
        when(mockClient.inspectExecCmd("exec-1")).thenReturn(inspect1);
        when(inspect1.exec()).thenReturn(inspectRes1);

        InspectExecCmd inspect2 = mock(InspectExecCmd.class);
        InspectExecResponse inspectRes2 = mock(InspectExecResponse.class);
        when(inspectRes2.getExitCodeLong()).thenReturn(137L);
        when(mockClient.inspectExecCmd("exec-2")).thenReturn(inspect2);
        when(inspect2.exec()).thenReturn(inspectRes2);

        InspectContainerCmd inspectContainerCmd = mock(InspectContainerCmd.class);
        when(mockClient.inspectContainerCmd("cid-1")).thenReturn(inspectContainerCmd);
        when(inspectContainerCmd.exec()).thenReturn(mock(InspectContainerResponse.class));

        // Subclass engine to inject mockClient & simulate kernel cgroup memory.peak = 12 MB (12288 KB)
        DockerExecutionEngine engine = new DockerExecutionEngine() {
            @Override
            protected DockerClient createDockerClient() {
                return mockClient;
            }

            @Override
            long readCgroupPeakMemoryBytes(DockerClient dockerClient, String containerId) {
                return 12L * 1024 * 1024;
            }
        };

        List<ExecuteMessage> results = engine.runInContainer(
                "cpp", "gcc:14-bookworm", new File("/tmp"), List.of("/app/Main"), List.of("20 22", "oom-case"), Map.of()
        );

        assertEquals(2, results.size());
        // Case 1: 正常通过且采集到精准 cgroup 峰值内存 12288 KB
        assertEquals(0, results.get(0).getExitValue());
        assertEquals("42", results.get(0).getMessage());
        assertNull(results.get(0).getErrorMessage());
        assertEquals(12288L, results.get(0).getMemory());

        // Case 2: Exit 137 精准判定为 Memory Limit Exceeded
        assertEquals(137, results.get(1).getExitValue());
        assertEquals(JudgeInfoMessageEnum.MEMORY_LIMIT_EXCEEDED.getValue(), results.get(1).getErrorMessage());

        // 确认 finally 强制删除了临时容器
        verify(removeCmd, times(2)).exec();
        verify(mockClient, never()).close();
    }

    @Test
    @DisplayName("全 5 种语言 Docker 沙箱均正确委托给统一引擎并在完成后清理临时源码目录")
    void allFiveDockerSandboxesDelegateToEngineAndCleanUpTempDirs() {
        DockerExecutionEngine mockEngine = mock(DockerExecutionEngine.class);
        when(mockEngine.compileInContainer(anyString(), anyString(), any(File.class), anyList(), anyMap()))
                .thenReturn(ExecuteMessage.builder().exitValue(0).message("").time(50L).memory(0L).build());
        when(mockEngine.runInContainer(anyString(), anyString(), any(File.class), anyList(), anyList(), anyMap(), any()))
                .thenReturn(List.of(ExecuteMessage.builder().exitValue(0).message("3").time(12L).memory(4096L).build()));

        JavaDockerCodeSandbox javaBox = new JavaDockerCodeSandbox();
        CppDockerCodeSandbox cppBox = new CppDockerCodeSandbox();
        CDockerCodeSandbox cBox = new CDockerCodeSandbox();
        Python3DockerCodeSandbox pyBox = new Python3DockerCodeSandbox();
        GoDockerCodeSandbox goBox = new GoDockerCodeSandbox();

        for (Object box : List.of(javaBox, cppBox, cBox, pyBox, goBox)) {
            ReflectionTestUtils.setField(box, "dockerExecutionEngine", mockEngine);
        }

        ExecuteCodeResponse rJava = javaBox.executeCode(ExecuteCodeRequest.builder()
                .language("java").code("public class Main {}").inputList(List.of("1 2")).build());
        ExecuteCodeResponse rCpp = cppBox.executeCode(ExecuteCodeRequest.builder()
                .language("cpp").code("int main(){return 0;}").inputList(List.of("1 2")).build());
        ExecuteCodeResponse rC = cBox.executeCode(ExecuteCodeRequest.builder()
                .language("c").code("int main(){return 0;}").inputList(List.of("1 2")).build());
        ExecuteCodeResponse rPy = pyBox.executeCode(ExecuteCodeRequest.builder()
                .language("python").code("print(3)").inputList(List.of("1 2")).build());
        ExecuteCodeResponse rGo = goBox.executeCode(ExecuteCodeRequest.builder()
                .language("go").code("package main\nfunc main(){}").inputList(List.of("1 2")).build());

        for (ExecuteCodeResponse res : List.of(rJava, rCpp, rC, rPy, rGo)) {
            assertEquals(QuestionSubmitStatusEnum.SUCCESS.getValue(), res.getStatus());
            assertEquals(List.of("3"), res.getOutputList());
            assertEquals(4096L, res.getJudgeInfo().getMemory());
            assertEquals(12L, res.getJudgeInfo().getTime());
        }

        // Java / C++ / C / Go 4 种编译型语言调用了容器内编译，Python 跳过编译
        verify(mockEngine, times(1)).compileInContainer(eq("java"), eq("eclipse-temurin:25-jdk-alpine"), any(), anyList(), anyMap());
        verify(mockEngine, times(1)).compileInContainer(eq("cpp"), eq("gcc:14-bookworm"), any(), anyList(), anyMap());
        verify(mockEngine, times(1)).compileInContainer(eq("c"), eq("gcc:14-bookworm"), any(), anyList(), anyMap());
        verify(mockEngine, times(1)).compileInContainer(eq("go"), eq("golang:1.23-alpine"), any(), anyList(), anyMap());
        verify(mockEngine, never()).compileInContainer(eq("python"), anyString(), any(), anyList(), anyMap());

        // 5 种语言均调用了容器内运行
        verify(mockEngine, times(5)).runInContainer(anyString(), anyString(), any(), anyList(), anyList(), anyMap(), any());
    }

    @Test void timeoutAndOutputLimitStopBeforeCgroupProbeAndCloseStreams() throws Exception {
        for(boolean outputLimit : List.of(false,true)) {
            var client=mock(DockerClient.class);
            var create=mock(ExecCreateCmd.class,RETURNS_SELF);
            var created=mock(ExecCreateCmdResponse.class);when(created.getId()).thenReturn("exec-test");
            when(client.execCreateCmd("cid-test")).thenReturn(create);when(create.exec()).thenReturn(created);
            var stats=mock(StatsCmd.class);when(client.statsCmd("cid-test")).thenReturn(stats);
            var statsStream=mock(Closeable.class);var execStream=mock(Closeable.class);
            when(stats.exec(any())).thenAnswer(inv->{ResultCallback<?> cb=inv.getArgument(0);cb.onStart(statsStream);return cb;});
            var start=mock(ExecStartCmd.class);when(client.execStartCmd("exec-test")).thenReturn(start);
            var kill=mock(KillContainerCmd.class);when(client.killContainerCmd("cid-test")).thenReturn(kill);
            when(start.exec(any())).thenAnswer(inv->{
                ResultCallback.Adapter<Frame> cb=inv.getArgument(0);cb.onStart(execStream);
                if(outputLimit) cb.onNext(new Frame(StreamType.STDOUT,"more-than-eight-bytes".getBytes(StandardCharsets.UTF_8)));
                return cb;
            });
            var engine=new DockerExecutionEngine() {
                @Override long readCgroupPeakMemoryBytes(DockerClient c,String id) {
                    fail("TLE/OLE 后不能再创建 cgroup exec");return 0;
                }
            };
            ExecuteMessage result=ReflectionTestUtils.invokeMethod(engine,"execInContainer",client,"cid-test",List.of("sleep","10"),null,5L,8,List.of(),true);
            assertNotNull(result);
            assertEquals(outputLimit?JudgeInfoMessageEnum.OUTPUT_LIMIT_EXCEEDED.getValue():JudgeInfoMessageEnum.TIME_LIMIT_EXCEEDED.getValue(),result.getErrorMessage());
            if(outputLimit) verify(kill).exec();
            verify(execStream,atLeastOnce()).close();verify(statsStream,atLeastOnce()).close();verify(stats).close();
            verify(client,never()).inspectExecCmd(anyString());
        }
    }

    @Test void imagePullTimeoutFailsAndClosesConnection() throws Exception {
        var client=mock(DockerClient.class);
        var images=mock(ListImagesCmd.class,RETURNS_SELF);when(client.listImagesCmd()).thenReturn(images);when(images.exec()).thenReturn(List.of());
        var pull=mock(PullImageCmd.class);when(client.pullImageCmd("missing-image")).thenReturn(pull);
        var completion=mock(PullImageResultCallback.class);when(completion.awaitCompletion(180,TimeUnit.SECONDS)).thenReturn(false);
        var stream=mock(Closeable.class);
        when(pull.exec(any(PullImageResultCallback.class))).thenAnswer(inv->{((PullImageResultCallback)inv.getArgument(0)).onStart(stream);return completion;});
        var engine=new DockerExecutionEngine();
        assertThrows(IllegalStateException.class,()->engine.ensureImagePresent(client,"missing-image"));
        verify(stream).close();
    }

    @Test void javaUsesContainerRelativeHeapLimit() {
        var engine=mock(DockerExecutionEngine.class);
        when(engine.runInContainer(anyString(),anyString(),any(),anyList(),anyList(),anyMap(),any()))
            .thenReturn(List.of(ExecuteMessage.builder().exitValue(0).message("3").time(1L).memory(4096L).build()));
        var java=new JavaDockerCodeSandbox();ReflectionTestUtils.setField(java,"dockerExecutionEngine",engine);
        java.runFile(new File("/tmp/Main.java"),List.of("1 2"));
        var command=org.mockito.ArgumentCaptor.forClass(List.class);
        verify(engine).runInContainer(eq("java"),anyString(),any(),command.capture(),anyList(),anyMap(),any());
        assertTrue(command.getValue().contains("-XX:MaxRAMPercentage=70.0"));
        assertFalse(command.getValue().stream().anyMatch(arg->arg.toString().startsWith("-Xmx")));
    }
}
