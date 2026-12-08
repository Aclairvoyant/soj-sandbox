package com.sjdddd.sojsandbox.monitor;

import com.sjdddd.sojsandbox.config.SandboxProperties;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.ThreadMXBean;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Node health heartbeat and system telemetry reporter aligned with soj-backend's Redis/HTTP contract.
 */
@Service
@Slf4j
public class NodeMonitorService {

    private static final String NODE_HEARTBEAT_KEY_PREFIX = "distributed:node:heartbeat:";
    private static final String NODE_MONITOR_KEY_PREFIX = "distributed:node:monitor:";

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private RestClient sandboxRestClient;

    @Resource
    private SandboxProperties sandboxProperties;

    @Value("${node.monitor.node-id:judge-node-1}")
    private String nodeId;

    @Value("${node.monitor.enabled:false}")
    private boolean monitorEnabled;

    @Value("${node.monitor.backend-url:http://localhost:8081/api/distributed/node/heartbeat}")
    private String backendUrl;

    private final java.util.concurrent.atomic.AtomicLong lastBackendReportNanos = new java.util.concurrent.atomic.AtomicLong(System.nanoTime() - TimeUnit.MINUTES.toNanos(5));
    private final java.util.concurrent.atomic.AtomicReference<Double> avgResponseTime = new java.util.concurrent.atomic.AtomicReference<>(0.0);
    private final AtomicInteger totalTasks = new AtomicInteger(0);
    private final AtomicInteger successTasks = new AtomicInteger(0);
    private final AtomicInteger failedTasks = new AtomicInteger(0);
    private final AtomicInteger activeTasks = new AtomicInteger(0);

    @Scheduled(fixedRateString = "${node.monitor.heartbeat-interval:15000}")
    public void sendHeartbeat() {
        if (!monitorEnabled) {
            return;
        }
        try {
            String heartbeatKey = NODE_HEARTBEAT_KEY_PREFIX + nodeId;
            long currentTime = System.currentTimeMillis();
            stringRedisTemplate.opsForValue().set(heartbeatKey, String.valueOf(currentTime), 30, TimeUnit.SECONDS);
            log.debug("Heartbeat sent for node {}: {}", nodeId, currentTime);
        } catch (Exception e) {
            log.error("Failed to send Redis heartbeat for node {}", nodeId, e);
        }
    }

    @Scheduled(fixedRateString = "${node.monitor.monitor-interval:30000}")
    public void collectAndReportMonitorData() {
        if (!monitorEnabled) {
            return;
        }
        try {
            SystemMonitorData monitorData = collectSystemMonitorData();
            reportMonitorDataToRedis(monitorData);
            if (System.nanoTime() - lastBackendReportNanos.get() >= TimeUnit.MINUTES.toNanos(5)) {
                lastBackendReportNanos.set(System.nanoTime());
                reportMonitorDataToBackend(monitorData);
            }
            log.debug("Reported telemetry for node {}: cpu={}%, mem={}%, disk={}%, active={}",
                    nodeId, monitorData.getCpuUsage(), monitorData.getMemoryUsage(),
                    monitorData.getDiskUsage(), monitorData.getActiveTasks());
        } catch (Exception e) {
            log.error("Failed to collect/report monitor data for node {}", nodeId, e);
        }
    }

    private SystemMonitorData collectSystemMonitorData() {
        SystemMonitorData data = new SystemMonitorData();
        try {
            OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
            if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOsBean) {
                double cpuLoad = sunOsBean.getCpuLoad();
                data.setCpuUsage(cpuLoad >= 0 ? round2(cpuLoad * 100.0) : 0.0);
            } else {
                data.setCpuUsage(0.0);
            }

            long maxMemory = osBean instanceof com.sun.management.OperatingSystemMXBean sun ? sun.getTotalMemorySize() : 0L;
            long usedMemory = osBean instanceof com.sun.management.OperatingSystemMXBean sun ? maxMemory - sun.getFreeMemorySize() : 0L;
            data.setMemoryUsage(maxMemory > 0 ? round2((double) usedMemory / maxMemory * 100.0) : 0.0);

            File root = new File(sandboxProperties.getWorkDir());
            if (!root.exists()) root = new File("/");
            long totalSpace = root.getTotalSpace();
            long usableSpace = root.getUsableSpace();
            data.setDiskUsage(totalSpace > 0 ? round2((double) (totalSpace - usableSpace) / totalSpace * 100.0) : 0.0);

            ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
            data.setThreadCount(threadBean.getThreadCount());

            data.setActiveTasks(activeTasks.get());
            data.setTotalTasks(totalTasks.get());
            data.setSuccessTasks(successTasks.get());
            data.setFailedTasks(failedTasks.get());
            data.setTimestamp(System.currentTimeMillis());
        } catch (Exception e) {
            log.warn("Failed to collect partial OS telemetry for node {}: {}", nodeId, e.getMessage());
        }
        return data;
    }

    private void reportMonitorDataToRedis(SystemMonitorData data) {
        String monitorKey = NODE_MONITOR_KEY_PREFIX + nodeId;
        String nowStr = String.valueOf(data.getTimestamp());

        Map<String, String> monitorMap = new HashMap<>();
        monitorMap.put("nodeId", nodeId);
        monitorMap.put("cpuUsage", String.valueOf(data.getCpuUsage()));
        monitorMap.put("memoryUsage", String.valueOf(data.getMemoryUsage()));
        monitorMap.put("diskUsage", String.valueOf(data.getDiskUsage()));
        monitorMap.put("sandboxActiveTasks", String.valueOf(data.getActiveTasks()));
        monitorMap.put("avgResponseTime", String.valueOf(Math.round(avgResponseTime.get())));
        monitorMap.put("activeTasks", String.valueOf(data.getActiveTasks()));
        monitorMap.put("totalTasks", String.valueOf(data.getTotalTasks()));
        monitorMap.put("successTasks", String.valueOf(data.getSuccessTasks()));
        monitorMap.put("failedTasks", String.valueOf(data.getFailedTasks()));
        monitorMap.put("threadCount", String.valueOf(data.getThreadCount()));
        monitorMap.put("lastUpdate", nowStr);
        monitorMap.put("timestamp", nowStr);

        stringRedisTemplate.opsForHash().putAll(monitorKey, monitorMap);
        stringRedisTemplate.expire(monitorKey, 120, TimeUnit.SECONDS);
    }

    private void reportMonitorDataToBackend(SystemMonitorData data) {
        try {
            URI uri = UriComponentsBuilder.fromUriString(backendUrl)
                    .queryParam("nodeId", nodeId)
                    .queryParam("cpuUsage", data.getCpuUsage())
                    .queryParam("memoryUsage", data.getMemoryUsage())
                    .queryParam("diskUsage", data.getDiskUsage())
                    .queryParam("activeTasks", data.getActiveTasks())
                    .build()
                    .encode()
                    .toUri();

            Map<?, ?> result = sandboxRestClient.post()
                    .uri(uri)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(sandboxProperties.getAuthHeader(), sandboxProperties.getAuthSecret())
                    .retrieve()
                    .body(Map.class);
            if (result == null || !Boolean.TRUE.equals(result.get("data"))) throw new IllegalStateException("后端拒绝节点心跳");
            log.debug("Pushed heartbeat telemetry to backend for node {}", nodeId);
        } catch (Exception e) {
            log.warn("Failed to push heartbeat telemetry to backend for node {}: {}", nodeId, e.getMessage());
        }
    }

    public int incrementActiveTasks() { return activeTasks.incrementAndGet(); }
    public int decrementActiveTasks() { return activeTasks.updateAndGet(n -> Math.max(0, n - 1)); }
    public void recordResponseTime(long ms) {
        avgResponseTime.updateAndGet(old -> old == 0 ? (double) ms : old * 0.7 + ms * 0.3);
    }
    @jakarta.annotation.PreDestroy
    public void deregister() {
        if (!monitorEnabled) return;
        try { stringRedisTemplate.delete(java.util.List.of(NODE_HEARTBEAT_KEY_PREFIX + nodeId, NODE_MONITOR_KEY_PREFIX + nodeId)); }
        catch (Exception e) { log.warn("清理节点心跳失败", e); }
    }

    public void setActiveTasks(int count) {
        activeTasks.set(Math.max(0, count));
    }

    public void incrementTotalTasks() {
        totalTasks.incrementAndGet();
    }

    public void incrementSuccessTasks() {
        successTasks.incrementAndGet();
    }

    public void incrementFailedTasks() {
        failedTasks.incrementAndGet();
    }

    public int getActiveTasks() {
        return activeTasks.get();
    }

    public int getTotalTasks() {
        return totalTasks.get();
    }

    public int getSuccessTasks() {
        return successTasks.get();
    }

    public int getFailedTasks() {
        return failedTasks.get();
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    @Data
    public static class SystemMonitorData {
        private double cpuUsage;
        private double memoryUsage;
        private double diskUsage;
        private int activeTasks;
        private int totalTasks;
        private int successTasks;
        private int failedTasks;
        private int threadCount;
        private long timestamp;
    }
}
