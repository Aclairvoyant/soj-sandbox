package com.sjdddd.sojsandbox.config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
@Component
@Profile("prod")
public class SandboxAuthValidator {
 public SandboxAuthValidator(@Value("${sandbox.auth-secret:}") String secret) {
  if (secret.isBlank() || "soj-dev-secret-change-in-prod".equals(secret)) throw new IllegalStateException("生产环境必须配置 SANDBOX_AUTH_SECRET");
 }
}
