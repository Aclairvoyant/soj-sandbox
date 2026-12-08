package com.sjdddd.sojsandbox.controller;
import com.sjdddd.sojsandbox.CodeSandBox;
import com.sjdddd.sojsandbox.config.SandboxProperties;
import com.sjdddd.sojsandbox.model.*;
import com.sjdddd.sojsandbox.monitor.NodeMonitorService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class MainControllerCapacityTest {
 @Test void saturationReturns503AndUserErrorsAreSuccessfulJudges() throws Exception {
  var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
  CodeSandBox box = req -> { entered.countDown();try {release.await();} catch(InterruptedException e){Thread.currentThread().interrupt();}
   return ExecuteCodeResponse.builder().status(3).judgeInfo(new JudgeInfo("Compile Error",0L,0L)).build();};
  var controller=new MainController(){@Override CodeSandBox resolveSandbox(String language){return box;}};
  var props=new SandboxProperties();props.setMaxConcurrentTasks(1);props.setAuthSecret("test");
  var monitor=new NodeMonitorService();
  ReflectionTestUtils.setField(controller,"sandboxProperties",props);ReflectionTestUtils.setField(controller,"nodeMonitorService",monitor);
  controller.initializePermits();var http=new MockHttpServletRequest();http.addHeader("X-Sandbox-Auth","test");
  var payload=ExecuteCodeRequest.builder().language("cpp").code("x").build();
  try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
   var task=executor.submit(()->controller.executeCode(payload,http));
   try { assertTrue(entered.await(2,TimeUnit.SECONDS));
    var error=assertThrows(ResponseStatusException.class,()->controller.executeCode(payload,http));assertEquals(503,error.getStatusCode().value());
    assertEquals(1,monitor.getActiveTasks());
   } finally {release.countDown();}
   task.get(2,TimeUnit.SECONDS);
  }
  assertEquals(0,monitor.getActiveTasks());assertEquals(0,monitor.getFailedTasks());assertEquals(1,monitor.getSuccessTasks());
 }
}
