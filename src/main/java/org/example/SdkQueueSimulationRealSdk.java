package org.example;

import com.checkout.CheckoutApi;
import com.checkout.CheckoutSdk;
import com.checkout.Environment;
import com.checkout.common.Currency;
import com.checkout.payments.RiskRequest;
import com.checkout.payments.request.Device;
import com.checkout.payments.request.Network;
import com.checkout.payments.request.PaymentRequest;
import com.checkout.payments.request.source.RequestTokenSource;
import com.checkout.payments.response.PaymentResponse;
import com.checkout.tokens.CardTokenRequest;
import com.checkout.tokens.CardTokenResponse;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.concurrent.ThreadLocalRandom;
import com.checkout.CheckoutApiException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Properties;

/**
 * SdkQueueSimulationRealSdk
 *
 * - Uses real Checkout SDK against sandbox (token -> payment).
 * - Compares BEFORE (ForkJoinPool.commonPool()) vs AFTER (dedicated ThreadPoolExecutor).
 * - Reuses a single PoolingHttpClientConnectionManager + HttpClientBuilder across runs
 *   to avoid resource accumulation between runs.
 *
 * WARNING: This code will call sandbox endpoints. Start with low concurrency.
 * Requires Java 11 and Checkout SDK on classpath.
 */
public class SdkQueueSimulationRealSdk {

    // ============================================================================
    // 🎯 AUTO-TUNED OPTIMAL CONFIGURATION (Dynamic Loading)
    // ============================================================================
    // These values can be overridden by .auto_tune_config file if it exists
    
    // 🧵 Thread Pool Configuration (Default values, can be overridden)
    private static int CLIENT_THREADS = 30;              // Application threads
    private static int SDK_DEDICATED_THREADS = 30;       // SDK executor threads
    
    // 🚦 Rate Limiting & Concurrency Control (Default values, can be overridden)
    private static int RATE_LIMITER_PERMITS = 35;        // Max concurrent requests
    private static Semaphore RATE_LIMITER;               // Will be initialized with permits
    
    // 🔗 Connection Pool Configuration (Default values, can be overridden)
    private static int CONNECTION_POOL_SIZE = 40;        // HTTP connection pool size
    
    // 📊 Test Execution Parameters
    static final int TASKS_PER_THREAD = 2;             // Tasks per client thread
    static final int ITERATIONS = 1;                   // Test iterations (for comparison)
    
    // 🔄 Retry Logic Configuration
    static final int MAX_RETRIES = 3;                  // Max retries for rate-limited requests
    static final long INITIAL_RETRY_DELAY_MS = 1000;   // Initial retry delay (exponential backoff)

    // ============================================================================
    // 📈 Progress Tracking & UI
    // ============================================================================
    private static final AtomicInteger PROG_COUNTER = new AtomicInteger(0);
    private static final int PROG_LINE_BREAK = 10;     // Progress display interval

    // ============================================================================
    // 🔧 Configuration Loading Methods
    // ============================================================================
    
    /**
     * Loads configuration from .auto_tune_config file if it exists.
     * This allows dynamic configuration without recompiling.
     */
    private static void loadAutoTuneConfig() {
        File configFile = new File(".auto_tune_config");
        if (configFile.exists()) {
            try (FileInputStream fis = new FileInputStream(configFile)) {
                Properties props = new Properties();
                props.load(fis);
                
                // Load configuration values
                CLIENT_THREADS = Integer.parseInt(props.getProperty("CLIENT_THREADS", String.valueOf(CLIENT_THREADS)));
                SDK_DEDICATED_THREADS = Integer.parseInt(props.getProperty("SDK_DEDICATED_THREADS", String.valueOf(SDK_DEDICATED_THREADS)));
                CONNECTION_POOL_SIZE = Integer.parseInt(props.getProperty("CONNECTION_POOL_SIZE", String.valueOf(CONNECTION_POOL_SIZE)));
                RATE_LIMITER_PERMITS = Integer.parseInt(props.getProperty("RATE_LIMITER", String.valueOf(RATE_LIMITER_PERMITS)));
                
                System.out.println("🔧 Loaded auto-tuned configuration:");
                System.out.println("   CLIENT_THREADS: " + CLIENT_THREADS);
                System.out.println("   SDK_DEDICATED_THREADS: " + SDK_DEDICATED_THREADS);
                System.out.println("   CONNECTION_POOL_SIZE: " + CONNECTION_POOL_SIZE);
                System.out.println("   RATE_LIMITER: " + RATE_LIMITER_PERMITS);
                System.out.println();
                
            } catch (IOException | NumberFormatException e) {
                System.err.println("⚠️ Warning: Could not load .auto_tune_config, using defaults");
                System.err.println("   Error: " + e.getMessage());
            }
        } else {
            System.out.println("ℹ️ Using default configuration (no .auto_tune_config found)");
            System.out.println("   CLIENT_THREADS: " + CLIENT_THREADS);
            System.out.println("   SDK_DEDICATED_THREADS: " + SDK_DEDICATED_THREADS);
            System.out.println("   CONNECTION_POOL_SIZE: " + CONNECTION_POOL_SIZE);
            System.out.println("   RATE_LIMITER: " + RATE_LIMITER_PERMITS);
            System.out.println();
        }
        
        // Initialize RATE_LIMITER with the loaded value
        RATE_LIMITER = new Semaphore(RATE_LIMITER_PERMITS);
    }

    public static void main(String[] args) throws Exception {
        // ============================================================================
        // 🔧 Load Auto-Tuned Configuration
        // ============================================================================
        loadAutoTuneConfig();
        
        // ---------------------------
        // Configurable credentials / channel (env var names requested)
        // ---------------------------
        final String publicKey = System.getenv().getOrDefault("CHECKOUT_DEFAULT_PUBLIC_KEY", "pk_placeholder");
        final String secretKey = System.getenv().get("CHECKOUT_DEFAULT_SECRET_KEY"); // required
        final String processingChannelId = System.getenv().getOrDefault("CHECKOUT_PROCESSING_CHANNEL_ID", "pc_7d7zlzlw4yauvjdwe4va6qvhpi");

        if (secretKey == null || secretKey.trim().isEmpty()) {
            System.err.println("ERROR: CHECKOUT_DEFAULT_SECRET_KEY environment variable is required. Set it and re-run.");
            System.exit(1);
        }

        System.out.println("=== Simulation using real Checkout SDK (with Rate Limiting) ===");
        System.out.printf("CLIENT_THREADS=%d SDK_DEDICATED_THREADS=%d CONNECTION_POOL_SIZE=%d%n",
                CLIENT_THREADS, SDK_DEDICATED_THREADS, CONNECTION_POOL_SIZE);
        System.out.printf("RATE_LIMITER=%d MAX_RETRIES=%d INITIAL_RETRY_DELAY=%dms%n",
                RATE_LIMITER.availablePermits(), MAX_RETRIES, INITIAL_RETRY_DELAY_MS);
        System.out.println("CHECKOUT_PUBLIC = " + publicKey);
        System.out.println("CHECKOUT_SECRET present: " + true);
        System.out.println("PROCESSING_CHANNEL_ID = " + processingChannelId);

        // Build a single connection manager + http client builder to reuse between runs
        final PoolingHttpClientConnectionManager cm = new PoolingHttpClientConnectionManager();
        cm.setMaxTotal(CONNECTION_POOL_SIZE);
        cm.setDefaultMaxPerRoute(CONNECTION_POOL_SIZE);

        final RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(5000)
                .setConnectTimeout(5000)
                .setSocketTimeout(20000)
                .build();

        final HttpClientBuilder clientBuilder = HttpClientBuilder.create()
                .setConnectionManager(cm)
                .setDefaultRequestConfig(requestConfig)
                .setConnectionTimeToLive(5, TimeUnit.SECONDS);

        // Run iterations (each iteration runs BEFORE then AFTER)
        List<String> iterationResults = new ArrayList<>();
        
        for (int iter = 0; iter < ITERATIONS; iter++) {
            System.out.println("\n" + "🔄".repeat(30) + " ITERATION " + (iter + 1) + "/" + ITERATIONS + " " + "🔄".repeat(30));
            
            System.out.println("\n=== RUN (BEFORE) : SDK without custom executor (commonPool) ===");
            long beforeStart = System.currentTimeMillis();
            runScenario(false, publicKey, secretKey, processingChannelId, clientBuilder, cm);
            long beforeEnd = System.currentTimeMillis();

            // give a short breather and close idle connections to avoid stale sockets accumulation
            cm.closeExpiredConnections();
            cm.closeIdleConnections(250, TimeUnit.MILLISECONDS);
            Thread.sleep(2000); // Increased break time for more stable comparison

            System.out.println("\n=== RUN (AFTER)  : SDK with dedicated ThreadPoolExecutor ===");
            long afterStart = System.currentTimeMillis();
            runScenario(true, publicKey, secretKey, processingChannelId, clientBuilder, cm);
            long afterEnd = System.currentTimeMillis();

            // Store results for final comparison
            iterationResults.add(String.format("Iteration %d: CommonPool=%dms, Dedicated=%dms", 
                iter + 1, beforeEnd - beforeStart, afterEnd - afterStart));

            // again cleanup between iterations
            cm.closeExpiredConnections();
            cm.closeIdleConnections(250, TimeUnit.MILLISECONDS);
            Thread.sleep(2000);
        }

        // Print final comparison
        System.out.println("\n" + "📊".repeat(20) + " FINAL COMPARISON " + "📊".repeat(20));
        for (String result : iterationResults) {
            System.out.println(result);
        }

        // final cleanup
        try {
            cm.shutdown();
        } catch (Exception ignored) {
        }

        System.out.println("\n=== ALL RUNS FINISHED ===");
    }

    /**
     * Utility method to create token request with retry logic
     */
    private static CompletableFuture<CardTokenResponse> requestTokenWithRetry(
            CheckoutApi checkoutApi, CardTokenRequest cardReq, int attemptNumber) {
        
        // Rate limiting: acquire permit before making request
        try {
            RATE_LIMITER.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return CompletableFuture.failedFuture(e);
        }
        
        CompletableFuture<CardTokenResponse> future = checkoutApi.tokensClient().requestCardToken(cardReq);
        
        return future.handle((result, throwable) -> {
            RATE_LIMITER.release(); // Always release the permit
            
            if (throwable != null && throwable.getCause() instanceof CheckoutApiException) {
                CheckoutApiException apiEx = (CheckoutApiException) throwable.getCause();
                if (apiEx.getHttpStatusCode() == 429 && attemptNumber < MAX_RETRIES) {
                    // Rate limited, retry with exponential backoff
                    long delayMs = INITIAL_RETRY_DELAY_MS * (1L << attemptNumber);
                    System.out.printf("[Token] Rate limited (attempt %d/%d), retrying in %dms%n", 
                                     attemptNumber + 1, MAX_RETRIES, delayMs);
                    
                    return CompletableFuture.supplyAsync(() -> {
                        try {
                            Thread.sleep(delayMs);
                            return requestTokenWithRetry(checkoutApi, cardReq, attemptNumber + 1).join();
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
                }
            }
            
            if (throwable != null) {
                return CompletableFuture.<CardTokenResponse>failedFuture(throwable);
            }
            return CompletableFuture.completedFuture(result);
        }).thenCompose(Function.identity());
    }

    /**
     * Utility method to create payment request with retry logic
     */
    private static CompletableFuture<PaymentResponse> requestPaymentWithRetry(
            CheckoutApi checkoutApi, PaymentRequest paymentRequest, int attemptNumber) {
        
        // Rate limiting: acquire permit before making request
        try {
            RATE_LIMITER.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return CompletableFuture.failedFuture(e);
        }
        
        CompletableFuture<PaymentResponse> future = checkoutApi.paymentsClient().requestPayment(paymentRequest);
        
        return future.handle((result, throwable) -> {
            RATE_LIMITER.release(); // Always release the permit
            
            if (throwable != null && throwable.getCause() instanceof CheckoutApiException) {
                CheckoutApiException apiEx = (CheckoutApiException) throwable.getCause();
                if (apiEx.getHttpStatusCode() == 429 && attemptNumber < MAX_RETRIES) {
                    // Rate limited, retry with exponential backoff
                    long delayMs = INITIAL_RETRY_DELAY_MS * (1L << attemptNumber);
                    System.out.printf("[Payment] Rate limited (attempt %d/%d), retrying in %dms%n", 
                                     attemptNumber + 1, MAX_RETRIES, delayMs);
                    
                    return CompletableFuture.supplyAsync(() -> {
                        try {
                            Thread.sleep(delayMs);
                            return requestPaymentWithRetry(checkoutApi, paymentRequest, attemptNumber + 1).join();
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
                }
            }
            
            if (throwable != null) {
                return CompletableFuture.<PaymentResponse>failedFuture(throwable);
            }
            return CompletableFuture.completedFuture(result);
        }).thenCompose(Function.identity());
    }

    private static void runScenario(boolean useDedicatedExecutor,
                                    String publicKey,
                                    String secretKey,
                                    String processingChannelId,
                                    HttpClientBuilder clientBuilder,
                                    PoolingHttpClientConnectionManager cm) throws InterruptedException {

        // app-level thread pool simulating your application threads
        final ExecutorService appThreads = Executors.newFixedThreadPool(
                Math.min(CLIENT_THREADS, 200),
                new NamedThreadFactory("app-thread-"));

        // Prepare SDK instance: with or without executor
        CheckoutApi checkoutApi;
        ThreadPoolExecutor sdkExecutor = null;
        if (useDedicatedExecutor) {
            // ensure a positive number of threads and sensible default if configured poorly
            final int sdkThreads = SDK_DEDICATED_THREADS > 0 ? SDK_DEDICATED_THREADS : Math.max(1, CONNECTION_POOL_SIZE / 2);
            System.out.printf("Using dedicated SDK executor with %d threads (configured=%d, pool=%d)%n",
                    sdkThreads, SDK_DEDICATED_THREADS, CONNECTION_POOL_SIZE);

            final BlockingQueue<Runnable> queue = new ArrayBlockingQueue<>(Math.max(16, CONNECTION_POOL_SIZE * 2));
            final AtomicInteger counter = new AtomicInteger(1);
            ThreadFactory tf = r -> new Thread(r, "cko-sdk-" + counter.getAndIncrement());
            sdkExecutor = new ThreadPoolExecutor(
                    sdkThreads, sdkThreads, 0L, TimeUnit.MILLISECONDS,
                    queue, tf, new ThreadPoolExecutor.CallerRunsPolicy());

            checkoutApi = CheckoutSdk.builder()
                    .staticKeys()
                    .publicKey(publicKey)
                    .secretKey(secretKey)
                    .environment(Environment.SANDBOX)
                    .httpClientBuilder(clientBuilder)
                    .executor(sdkExecutor)
                    .build();
        } else {
            // don't pass executor -> builder uses ForkJoinPool.commonPool() by default
            checkoutApi = CheckoutSdk.builder()
                    .staticKeys()
                    .publicKey(publicKey)
                    .secretKey(secretKey)
                    .environment(Environment.SANDBOX)
                    .httpClientBuilder(clientBuilder)
                    .build();
        }

        // prepare common objects used for each request
        final Network network = Network.builder().ipv4("192.168.1.1").build();
        final Device device = Device.builder()
                .acceptHeader("Accept:  *.*, q=0.1")
                .javaEnabled(false)
                .language("en-GB")
                .colorDepth("24")
                .screenHeight("800")
                .screenWidth("400")
                .timezone("-120")
                .userAgent("sdk-simulation/1.0")
                .network(network)
                .build();
        final RiskRequest riskRequest = RiskRequest.builder().enabled(true).device(device).build();

        final List<Long> totals = Collections.synchronizedList(new ArrayList<>());
        final List<Long> tokenLatencies = Collections.synchronizedList(new ArrayList<>());
        final List<Long> paymentLatencies = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> leasedAtToken = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch latch = new CountDownLatch(CLIENT_THREADS * TASKS_PER_THREAD);
        final long scenarioStart = System.currentTimeMillis();

        // reset progress counter for readability
        PROG_COUNTER.set(0);

        for (int i = 0; i < CLIENT_THREADS; i++) {
            final int threadIndex = i;
            appThreads.submit(() -> {
                try {
                    // Stagger the start of each thread to reduce initial burst
                    Thread.sleep(threadIndex * 100); // 100ms delay per thread
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                
                for (int t = 0; t < TASKS_PER_THREAD; t++) {
                    final long tStart = System.currentTimeMillis();
                    final long tokenStart = System.currentTimeMillis();

                    // Create card token request (use ephemeral card for sandbox)
                    final CardTokenRequest cardReq = CardTokenRequest.builder()
                            .number("4556085951507152")
                            .expiryMonth(12)
                            .expiryYear(2025)
                            .build();

                    // call tokensClient asynchronously with retry logic
                    CompletableFuture<CardTokenResponse> tokenFuture = requestTokenWithRetry(checkoutApi, cardReq, 0);

                    tokenFuture.whenComplete((tokenResp, tokenEx) -> {
                        long tokenEnd = System.currentTimeMillis();
                        if (tokenEx != null) {
                            String errorMsg = tokenEx.getMessage();
                            if (tokenEx.getCause() instanceof CheckoutApiException) {
                                CheckoutApiException apiEx = (CheckoutApiException) tokenEx.getCause();
                                errorMsg = String.format("HTTP %d: %s", apiEx.getHttpStatusCode(), apiEx.getMessage());
                            }
                            System.err.println("Token request error: " + errorMsg);
                            // mark error at token stage as "!"
                            System.out.print("!");
                            int c = PROG_COUNTER.incrementAndGet();
                            if (c % PROG_LINE_BREAK == 0) System.out.println(" " + c);
                            System.out.flush();
                            latch.countDown();
                            return;
                        }
                        
                        // Record token latency
                        tokenLatencies.add(tokenEnd - tokenStart);
                        // record leased connections at token time
                        try {
                            leasedAtToken.add(cm.getTotalStats().getLeased());
                        } catch (Exception ignored) {
                        }

                        // build payment request using variable processingChannelId
                        final RequestTokenSource tokenSource = RequestTokenSource.builder().token(tokenResp.getToken()).build();
                        final PaymentRequest paymentRequest = PaymentRequest.builder()
                                .source(tokenSource)
                                .capture(false)
                                .reference(UUID.randomUUID().toString())
                                .amount(10L)
                                .currency(Currency.EUR)
                                .processingChannelId(processingChannelId)
                                .risk(riskRequest)
                                .build();

                        // schedule payment async with retry logic
                        final long paymentStart = System.currentTimeMillis();
                        CompletableFuture<PaymentResponse> paymentFuture = requestPaymentWithRetry(checkoutApi, paymentRequest, 0);

                        paymentFuture.whenComplete((paymentResp, payEx) -> {
                            long tEnd = System.currentTimeMillis();
                            long paymentEnd = System.currentTimeMillis();
                            
                            if (payEx != null) {
                                String errorMsg = payEx.getMessage();
                                if (payEx.getCause() instanceof CheckoutApiException) {
                                    CheckoutApiException apiEx = (CheckoutApiException) payEx.getCause();
                                    errorMsg = String.format("HTTP %d: %s", apiEx.getHttpStatusCode(), apiEx.getMessage());
                                }
                                System.err.println("Payment request error: " + errorMsg);
                                // mark error
                                System.out.print("!");
                            } else {
                                // Record successful payment latency
                                paymentLatencies.add(paymentEnd - paymentStart);
                                // mark success
                                totals.add(tEnd - tStart);
                                System.out.print(".");
                            }

                            // print newline occasionally to keep console readable
                            int c = PROG_COUNTER.incrementAndGet();
                            if (c % PROG_LINE_BREAK == 0) {
                                System.out.println(" " + c);
                            }
                            System.out.flush();

                            // occasional debug of pool stats
                            if (ThreadLocalRandom.current().nextInt(100) < 3) {
                                try {
                                    System.out.printf("DEBUG pool stats: leased=%d available=%d pending=%d%n",
                                            cm.getTotalStats().getLeased(), cm.getTotalStats().getAvailable(), cm.getTotalStats().getPending());
                                } catch (Exception ignored) {
                                }
                            }
                            latch.countDown();
                        });
                    });
                }
            });
        }

        // wait for all tasks to complete or timeout (safety)
        System.out.printf("⏳ Waiting for %d tasks to complete...\n", CLIENT_THREADS * TASKS_PER_THREAD);
        boolean completed = latch.await(120, TimeUnit.SECONDS); // Reduced timeout from 600 to 120 seconds
        long scenarioEnd = System.currentTimeMillis();
        
        if (!completed) {
            System.err.printf("⚠️  TIMEOUT: Only %d/%d tasks completed in 120 seconds\n", 
                             (CLIENT_THREADS * TASKS_PER_THREAD) - (int)latch.getCount(),
                             CLIENT_THREADS * TASKS_PER_THREAD);
        } else {
            System.out.printf("✅ All %d tasks completed in %d ms\n", 
                             CLIENT_THREADS * TASKS_PER_THREAD, scenarioEnd - scenarioStart);
        }

        // orderly shutdown of appThreads
        appThreads.shutdown();
        try {
            if (!appThreads.awaitTermination(5, TimeUnit.SECONDS)) {
                appThreads.shutdownNow();
            }
        } catch (InterruptedException e) {
            appThreads.shutdownNow();
            Thread.currentThread().interrupt();
        }

        // shutdown sdk executor if dedicated
        if (sdkExecutor != null) {
            sdkExecutor.shutdown();
            try {
                if (!sdkExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                    sdkExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                sdkExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        // print summary
        if (!completed) {
            System.err.println("Not all tasks completed in time. Collected: " + totals.size());
        }
        printSummary(useDedicatedExecutor, scenarioEnd - scenarioStart, totals, tokenLatencies, paymentLatencies, leasedAtToken, cm);
    }

    private static void printSummary(boolean dedicated, long wallMs, List<Long> totals, 
                                     List<Long> tokenLatencies, List<Long> paymentLatencies,
                                     List<Integer> leasedAtToken, PoolingHttpClientConnectionManager cm) {
        String executorType = dedicated ? "DEDICATED_EXECUTOR" : "COMMON_POOL";
        System.out.println("\n" + "=".repeat(60));
        System.out.println("=== SUMMARY (" + executorType + ") ===");
        System.out.println("=".repeat(60));
        System.out.println("Wall clock (ms): " + wallMs);
        
        if (totals.isEmpty()) {
            System.out.println("❌ No successful payments recorded.");
        } else {
            List<Long> s = new ArrayList<>(totals);
            Collections.sort(s);
            double avg = s.stream().mapToLong(Long::longValue).average().orElse(0);
            System.out.printf("✅ Total End-to-End Latency:\n");
            System.out.printf("   Success count: %d\n", s.size());
            System.out.printf("   Average: %.1f ms\n", avg);
            System.out.printf("   Median (p50): %d ms\n", percentile(s, 50));
            System.out.printf("   p95: %d ms\n", percentile(s, 95));
            System.out.printf("   p99: %d ms\n", percentile(s, 99));
            System.out.printf("   Max: %d ms\n", s.get(s.size()-1));
            System.out.printf("   Min: %d ms\n", s.get(0));
        }
        
        // Token latency breakdown
        if (!tokenLatencies.isEmpty()) {
            List<Long> tokenSorted = new ArrayList<>(tokenLatencies);
            Collections.sort(tokenSorted);
            double tokenAvg = tokenSorted.stream().mapToLong(Long::longValue).average().orElse(0);
            System.out.printf("\n🎫 Token Request Latency:\n");
            System.out.printf("   Average: %.1f ms\n", tokenAvg);
            System.out.printf("   Median (p50): %d ms\n", percentile(tokenSorted, 50));
            System.out.printf("   p95: %d ms\n", percentile(tokenSorted, 95));
            System.out.printf("   Max: %d ms\n", tokenSorted.get(tokenSorted.size()-1));
        }
        
        // Payment latency breakdown
        if (!paymentLatencies.isEmpty()) {
            List<Long> paymentSorted = new ArrayList<>(paymentLatencies);
            Collections.sort(paymentSorted);
            double paymentAvg = paymentSorted.stream().mapToLong(Long::longValue).average().orElse(0);
            System.out.printf("\n💳 Payment Request Latency:\n");
            System.out.printf("   Average: %.1f ms\n", paymentAvg);
            System.out.printf("   Median (p50): %d ms\n", percentile(paymentSorted, 50));
            System.out.printf("   p95: %d ms\n", percentile(paymentSorted, 95));
            System.out.printf("   Max: %d ms\n", paymentSorted.get(paymentSorted.size()-1));
        }
        
        // Throughput calculation
        if (!totals.isEmpty() && wallMs > 0) {
            double throughput = (double) totals.size() / wallMs * 1000.0;
            System.out.printf("\n📊 Throughput: %.2f requests/second\n", throughput);
        }
        
        // connection pool stats
        try {
            System.out.printf("\n🔗 Connection Pool Stats:\n");
            System.out.printf("   Leased: %d\n", cm.getTotalStats().getLeased());
            System.out.printf("   Available: %d\n", cm.getTotalStats().getAvailable());
            System.out.printf("   Pending: %d\n", cm.getTotalStats().getPending());
        } catch (Exception e) {
            System.out.println("   Connection pool stats unavailable: " + e.getMessage());
        }
        
        if (!leasedAtToken.isEmpty()) {
            double avgLeased = leasedAtToken.stream().mapToInt(Integer::intValue).average().orElse(0);
            System.out.printf("   Avg leased during token requests: %.2f\n", avgLeased);
        }
        
        System.out.println("=".repeat(60));
    }

    private static long percentile(List<Long> sorted, int p) {
        if (sorted.isEmpty()) return 0;
        int idx = (int)Math.ceil(p/100.0*sorted.size()) - 1;
        idx = Math.max(0, Math.min(sorted.size()-1, idx));
        return sorted.get(idx);
    }

    // Named thread factory
    static class NamedThreadFactory implements ThreadFactory {
        private final String prefix;
        private final AtomicInteger counter = new AtomicInteger(1);
        NamedThreadFactory(String prefix) { this.prefix = prefix; }
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, prefix + counter.getAndIncrement());
            t.setDaemon(false);
            return t;
        }
    }
}