package com.sjdddd.sojsandbox.docker;
import com.sjdddd.sojsandbox.config.SandboxProperties;
import com.sjdddd.sojsandbox.model.ExecuteCodeRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="RUN_DOCKER_TESTS", matches="true")
class DockerExecutionIntegrationTest {
 @TempDir Path work;
 @Test void eofAndTmpIsolationAreReal() throws Exception {
  Files.writeString(work.resolve("Main.py"),"import sys,os\nprint(len(sys.stdin.read()))\nprint(os.path.exists('/tmp/state'))\nopen('/tmp/state','w').close()\n");
  work.toFile().setReadable(true,false);work.toFile().setExecutable(true,false);
  var engine=new DockerExecutionEngine();var props=new SandboxProperties();
  ReflectionTestUtils.setField(engine,"sandboxProperties",props);
  try {
   var results=engine.runInContainer("python","python:3.12-alpine",work.toFile(),List.of("python3","-I","/app/Main.py"),List.of("ab\n","cd"),Map.of());
   assertEquals(2,results.size()); assertNull(results.getFirst().getErrorMessage());
   assertEquals("3\nFalse",results.getFirst().getMessage());assertEquals("2\nFalse",results.get(1).getMessage());
  } finally {engine.shutdown();}
 }
}
