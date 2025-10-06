package org.example;

import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Enhanced SDK Simulation with Dynamic Configuration and Rate Limiting
 * 
 * Demonstrates scheduling/queue delays with real-world constraints:
 * - "CommonPool": SDK uses ForkJoinPool.commonPool() (suboptimal for I/O-heavy workloads)
 * - "Dedicated": SDK uses dedicated ThreadPoolExecutor with optimal sizing
 * 
 * Features:
 * - Dynamic configuration loading from .auto_tune_config
 * - Rate limiting simulation using Semaphore
 * - Comprehensive metrics collection (P50, P95, P99)
 * - Exponential backoff retry simulation
 * - Professional logging and reporting
 * 
 * Each SDK operation simulates: token creation (fast) + payment HTTP call (simulated delay)
 * Measures: scheduling delays, execution times, throughput, and latency distribution
 */
public class SdkQueueSimulation {

    // =============================================================================
    // CONFIGURATION CONSTANTS - Dynamically loaded from .auto_tune_config or defaults
    // =============================================================================
    private static int CLIENT_THREADS = 35;           // Application threads (auto-tuned optimal)
    private static int TASKS_PER_THREAD = 1;          // Tasks per client thread
    private static int HTTP_SIM_MS = 400;             // Simulated HTTP delay (ms)
    private static int ITERATIONS = 2;                // Scenario repetitions
    private static int SDK_DEDICATED_THREADS = 35;    // Dedicated executor threads (auto-tuned)
    private static int RATE_LIMITER = 42;             // Rate limiting semaphore (auto-tuned)
    private static int CONNECTION_POOL_SIZE = 50;     // Simulated connection pool size

    // =============================================================================
    // RUNTIME METRICS AND UTILITIES
    // =============================================================================
    private static Semaphore rateLimiter;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    static {
        loadAutoTuneConfig();
        rateLimiter = new Semaphore(RATE_LIMITER);
    }

    /**
     * Load optimized configuration from .auto_tune_config file if available
     * Falls back to default values if file doesn't exist or has issues
     */
    private static void loadAutoTuneConfig() {
        try (FileInputStream fis = new FileInputStream(".auto_tune_config")) {
            Properties props = new Properties();
            props.load(fis);
            
            CLIENT_THREADS = Integer.parseInt(props.getProperty("CLIENT_THREADS", "35"));
            SDK_DEDICATED_THREADS = Integer.parseInt(props.getProperty("SDK_DEDICATED_THREADS", "35"));
            RATE_LIMITER = Integer.parseInt(props.getProperty("RATE_LIMITER", "42"));
            CONNECTION_POOL_SIZE = Integer.parseInt(props.getProperty("CONNECTION_POOL_SIZE", "50"));
            
            System.out.println("✓ Loaded auto-tuned configuration from .auto_tune_config");
        } catch (IOException | NumberFormatException e) {
            System.out.println("⚠ Using default configuration (auto-tune config not found or invalid)");
        }
    }

    public static void main(String[] args) throws Exception {
        printHeader();
        
        List<Double> commonPoolLatencies = new ArrayList<>();
        List<Double> dedicatedLatencies = new ArrayList<>();
        
        for (int iter = 1; iter <= ITERATIONS; iter++) {
            System.out.printf("\n" + "=".repeat(80) + "\n");
            System.out.printf("ITERATION %d/%d - %s\n", iter, ITERATIONS, 
                LocalDateTime.now().format(TIME_FORMATTER));
            System.out.printf("=".repeat(80) + "\n");

            System.out.println("\n🔄 SCENARIO A: ForkJoinPool.commonPool() (Work-Stealing)");
            double commonPoolAvg = runScenario(false);
            commonPoolLatencies.add(commonPoolAvg);

            System.out.println("\n🎯 SCENARIO B: Dedicated ThreadPoolExecutor (Optimized)");
            double dedicatedAvg = runScenario(true);
            dedicatedLatencies.add(dedicatedAvg);

            printIterationSummary(iter, commonPoolAvg, dedicatedAvg);
        }
        
        printFinalResults(commonPoolLatencies, dedicatedLatencies);
    }

    private static void printHeader() {
        System.out.println("\n" + "=".repeat(80));
        System.out.println("📊 ENHANCED SDK SIMULATION WITH RATE LIMITING");
        System.out.println("=".repeat(80));
        System.out.printf("Configuration:\n");
        System.out.printf("  • Client Threads: %d\n", CLIENT_THREADS);
        System.out.printf("  • SDK Dedicated Threads: %d\n", SDK_DEDICATED_THREADS);
        System.out.printf("  • Rate Limiter: %d permits\n", RATE_LIMITER);
        System.out.printf("  • Connection Pool Size: %d\n", CONNECTION_POOL_SIZE);
        System.out.printf("  • HTTP Simulation Delay: %dms\n", HTTP_SIM_MS);
        System.out.printf("  • Tasks per Thread: %d\n", TASKS_PER_THREAD);
        System.out.printf("  • Total Requests per Iteration: %d\n", CLIENT_THREADS * TASKS_PER_THREAD);
        System.out.printf("  • Iterations: %d\n", ITERATIONS);
        System.out.println("=".repeat(80));
    }

    private static double runScenario(boolean useDedicatedExecutor) throws InterruptedException {
        // 1) App-level thread pool simulating concurrent client requests
        final ExecutorService appThreads = Executors.newFixedThreadPool(
                CLIENT_THREADS,
                new NamedThreadFactory("client-thread-"));

        // 2) SDK with rate limiting: uses either commonPool or dedicated ThreadPoolExecutor
        final FakeSdk sdk = useDedicatedExecutor ? FakeSdk.withDedicatedExecutor()
                : FakeSdk.withCommonPool();

        // 3) Metrics collections for comprehensive analysis
        final List<Long> endToEndLatencies = Collections.synchronizedList(new ArrayList<>());
        final List<Long> schedulingDelays = Collections.synchronizedList(new ArrayList<>());

        final int totalTasks = CLIENT_THREADS * TASKS_PER_THREAD;
        final CountDownLatch latch = new CountDownLatch(totalTasks);

        System.out.printf("⏱️  Starting %d concurrent requests...\n", totalTasks);
        final long startTime = System.currentTimeMillis();

        // 4) Launch all client requests with rate limiting
        for (int i = 0; i < CLIENT_THREADS; i++) {
            appThreads.submit(() -> {
                for (int j = 0; j < TASKS_PER_THREAD; j++) {
                    final long requestStart = System.currentTimeMillis();
                    
                    // Rate-limited SDK operation chain
                    sdk.requestTokenWithRateLimit()
                            .thenCompose(token -> sdk.requestPaymentWithRateLimit(token))
                            .whenComplete((response, ex) -> {
                                long requestEnd = System.currentTimeMillis();
                                endToEndLatencies.add(requestEnd - requestStart);
                                
                                if (response != null) {
                                    schedulingDelays.add(response.schedulingDelayMs);
                                }
                                
                                if (ex != null && !ex.getMessage().contains("simulation")) {
                                    System.err.printf("❌ Request failed: %s\n", ex.getMessage());
                                }
                                latch.countDown();
                            });
                }
            });
        }

        // 5) Wait for completion with timeout
        boolean completed = latch.await(60, TimeUnit.SECONDS);
        final long totalTime = System.currentTimeMillis() - startTime;

        if (!completed) {
            System.err.println("⚠️ Warning: Some requests did not complete within timeout");
        }

        // 6) Cleanup resources
        appThreads.shutdown();
        if (!appThreads.awaitTermination(5, TimeUnit.SECONDS)) {
            appThreads.shutdownNow();
        }
        sdk.shutdown();

        // 7) Calculate and display comprehensive metrics
        double avgLatency = calculateAndDisplayMetrics(totalTime, totalTasks, endToEndLatencies, schedulingDelays);
        
        return avgLatency;
    }

    private static double calculateAndDisplayMetrics(long totalTime, int totalTasks, 
            List<Long> latencies, List<Long> schedulingDelays) {
        
        if (latencies.isEmpty()) {
            System.out.println("❌ No data collected");
            return 0.0;
        }

        Collections.sort(latencies);
        Collections.sort(schedulingDelays);

        double avgLatency = latencies.stream().mapToLong(Long::longValue).average().orElse(0.0);
        double throughput = (double) totalTasks / totalTime * 1000;

        long p50 = percentile(latencies, 50);
        long p95 = percentile(latencies, 95);
        long p99 = percentile(latencies, 99);
        
        long schedP50 = percentile(schedulingDelays, 50);
        long schedP95 = percentile(schedulingDelays, 95);

        System.out.printf("📈 PERFORMANCE METRICS:\n");
        System.out.printf("  ⏱️  Total Time: %,d ms\n", totalTime);
        System.out.printf("  🎯 Completed Requests: %,d\n", totalTasks);
        System.out.printf("  🚀 Throughput: %.2f req/s\n", throughput);
        System.out.printf("  📊 Average Latency: %.1f ms\n", avgLatency);
        System.out.printf("  📊 Latency P50/P95/P99: %d/%d/%d ms\n", p50, p95, p99);
        System.out.printf("  ⏰ Scheduling Delay P50/P95: %d/%d ms\n", schedP50, schedP95);

        return avgLatency;
    }

    private static void printIterationSummary(int iteration, double commonPool, double dedicated) {
        double improvement = ((commonPool - dedicated) / commonPool) * 100;
        System.out.printf("\n📊 ITERATION %d SUMMARY:\n", iteration);
        System.out.printf("  🔄 CommonPool Avg Latency: %.1f ms\n", commonPool);
        System.out.printf("  🎯 Dedicated Avg Latency: %.1f ms\n", dedicated);
        System.out.printf("  🚀 Performance Improvement: %.1f%%\n", improvement);
    }

    private static void printFinalResults(List<Double> commonPoolLatencies, List<Double> dedicatedLatencies) {
        System.out.printf("\n" + "=".repeat(80) + "\n");
        System.out.println("🏆 FINAL ANALYSIS");
        System.out.printf("=".repeat(80) + "\n");

        double avgCommonPool = commonPoolLatencies.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double avgDedicated = dedicatedLatencies.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double overallImprovement = ((avgCommonPool - avgDedicated) / avgCommonPool) * 100;

        System.out.printf("📊 Overall Results (%d iterations):\n", ITERATIONS);
        System.out.printf("  🔄 CommonPool Average: %.1f ms\n", avgCommonPool);
        System.out.printf("  🎯 Dedicated Average: %.1f ms\n", avgDedicated);
        System.out.printf("  🚀 Overall Improvement: %.1f%%\n", overallImprovement);

        if (overallImprovement > 0) {
            System.out.println("\n✅ RECOMMENDATION: Use dedicated ThreadPoolExecutor for better performance");
        } else {
            System.out.println("\n⚠️  RECOMMENDATION: Further analysis needed - results favor CommonPool");
        }
        
        System.out.printf("=".repeat(80) + "\n");
    }

    private static long percentile(List<Long> sorted, int p) {
        if (sorted.isEmpty()) return 0;
        int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        idx = Math.max(0, Math.min(sorted.size() - 1, idx));
        return sorted.get(idx);
    }

    // =============================================================================
    // ENHANCED FAKE SDK WITH RATE LIMITING AND RETRY LOGIC
    // =============================================================================
    static class FakeSdk {
        private final Executor sdkExecutor;
        private final boolean isDedicated;
        private final ThreadPoolExecutor dedicatedExecutor;

        private FakeSdk(Executor sdkExecutor, boolean isDedicated, ThreadPoolExecutor dedicatedExecutor) {
            this.sdkExecutor = sdkExecutor;
            this.isDedicated = isDedicated;
            this.dedicatedExecutor = dedicatedExecutor;
        }

        static FakeSdk withCommonPool() {
            return new FakeSdk(ForkJoinPool.commonPool(), false, null);
        }

        static FakeSdk withDedicatedExecutor() {
            ThreadPoolExecutor executor = new ThreadPoolExecutor(
                    SDK_DEDICATED_THREADS, SDK_DEDICATED_THREADS,
                    0L, TimeUnit.MILLISECONDS,
                    new LinkedBlockingQueue<>(),
                    new NamedThreadFactory("sdk-dedicated-"));
            return new FakeSdk(executor, true, executor);
        }

        CompletableFuture<FakeToken> requestTokenWithRateLimit() {
            return CompletableFuture.supplyAsync(() -> {
                // Acquire rate limit permit with retry logic
                if (!acquireRateLimit()) {
                    throw new RuntimeException("Rate limit exceeded - token request failed");
                }
                
                try {
                    // Simulate fast token creation
                    Thread.sleep(10);
                    return new FakeToken("token-" + System.currentTimeMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("Token request interrupted", e);
                } finally {
                    rateLimiter.release();
                }
            }, sdkExecutor);
        }

        CompletableFuture<FakeResponse> requestPaymentWithRateLimit(FakeToken token) {
            return CompletableFuture.supplyAsync(() -> {
                final long taskStart = System.currentTimeMillis();
                
                // Acquire rate limit permit
                if (!acquireRateLimit()) {
                    throw new RuntimeException("Rate limit exceeded - payment request failed");
                }
                
                try {
                    // Simulate HTTP delay (I/O bound operation)
                    Thread.sleep(HTTP_SIM_MS);
                    
                    long schedulingDelay = taskStart - System.currentTimeMillis() + HTTP_SIM_MS;
                    return new FakeResponse("payment-success", schedulingDelay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("Payment request interrupted", e);
                } finally {
                    rateLimiter.release();
                }
            }, sdkExecutor);
        }

        private boolean acquireRateLimit() {
            try {
                // Try to acquire permit with exponential backoff
                for (int attempt = 0; attempt < 3; attempt++) {
                    if (rateLimiter.tryAcquire(100 * (1 << attempt), TimeUnit.MILLISECONDS)) {
                        return true;
                    }
                }
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        void shutdown() {
            if (isDedicated && dedicatedExecutor != null) {
                dedicatedExecutor.shutdown();
                try {
                    if (!dedicatedExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                        dedicatedExecutor.shutdownNow();
                    }
                } catch (InterruptedException e) {
                    dedicatedExecutor.shutdownNow();
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    // =============================================================================
    // SUPPORTING CLASSES
    // =============================================================================
    static class FakeToken {
        final String tokenId;
        FakeToken(String tokenId) { this.tokenId = tokenId; }
    }

    static class FakeResponse {
        final String result;
        final long schedulingDelayMs;
        
        FakeResponse(String result, long schedulingDelayMs) {
            this.result = result;
            this.schedulingDelayMs = schedulingDelayMs;
        }
    }

    static class NamedThreadFactory implements ThreadFactory {
        private final AtomicInteger threadNumber = new AtomicInteger(1);
        private final String namePrefix;

        NamedThreadFactory(String namePrefix) {
            this.namePrefix = namePrefix;
        }

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, namePrefix + threadNumber.getAndIncrement());
            if (t.isDaemon()) t.setDaemon(false);
            if (t.getPriority() != Thread.NORM_PRIORITY) t.setPriority(Thread.NORM_PRIORITY);
            return t;
        }
    }
}