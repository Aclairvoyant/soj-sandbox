package com.sjdddd.sojsandbox.template;
import com.sjdddd.sojsandbox.model.ExecuteMessage;
import com.sjdddd.sojsandbox.template.cpp.CppCodeSandboxTemplate;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class TemplateContractTest {
 @Test void cppAllowsRemoveAndComments() {
  class Box extends CppCodeSandboxTemplate { boolean matches(String s){return getDangerousCodePattern().matcher(s).find();} }
  var box=new Box();assertFalse(box.matches("std::remove(a.begin(),a.end(),1); // remove item"));
  assertTrue(box.matches("system(\"ls\");"));
 }
 @Test void runtimeDiagnosticsPreferStderr() {
  var box=new com.sjdddd.sojsandbox.template.cpp.CppNativeCodeSandbox();
  var result=box.getOutputResponse(List.of(ExecuteMessage.builder().exitValue(1).message("hello").errorMessage("division by zero").build()));
  assertEquals("division by zero",result.getMessage());
 }
}
