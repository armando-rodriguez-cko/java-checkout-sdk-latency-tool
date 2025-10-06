#!/bin/bash
# Auto-Tuner - Comprehensive Configuration Optimization
# Tests all key configuration parameters to find optimal settings

set -e

# Colors for output
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
PURPLE='\033[0;35m'
CYAN='\033[0;36m'
NC='\033[0m' # No Color

echo -e "${CYAN}🚀 Auto-Tuner: Configuration Optimization${NC}"
echo "=========================================="

# Load environment variables
if [ -f ".env" ]; then
    source .env
fi

# Check environment variables
if [ -z "$CHECKOUT_DEFAULT_PUBLIC_KEY" ] || [ -z "$CHECKOUT_DEFAULT_SECRET_KEY" ] || [ -z "$CHECKOUT_PROCESSING_CHANNEL_ID" ]; then
    echo -e "${RED}❌ Missing environment variables. Please ensure .env file exists.${NC}"
    exit 1
fi

# Create results directory
TIMESTAMP=$(date +"%Y%m%d_%H%M%S")
RESULTS_DIR="logs/auto_tune_results_$TIMESTAMP"
mkdir -p "$RESULTS_DIR"

echo -e "${PURPLE}📁 Results will be saved to: $RESULTS_DIR${NC}"
echo ""

# Optimized test configurations - comprehensive but efficient
# Format: "CLIENT_THREADS,RATE_LIMIT,SDK_THREADS,POOL_SIZE"
AUTO_TUNE_CONFIGS=(
    # Quick baseline tests
    "8,10,8,15"
    "10,12,10,18"
    "12,15,12,20"
    
    # Optimal region exploration (based on previous results)
    "15,18,15,25"
    "15,20,15,25"    # Previous best CommonPool
    "15,20,20,30"    # Variation
    "18,22,18,28"
    "20,25,20,30"    # Previous good performer
    "20,30,20,35"
    "25,30,25,35"
    
    # High performance tests
    "30,35,30,40"    # Previous best overall
    "30,40,30,45"    # Alternative
    "32,40,32,45"    # Slightly higher
    "35,42,35,50"    # Edge case
    
    # Edge cases for limits
    "40,48,40,55"    # High scale test
)

# Cleanup function
cleanup_resources() {
    echo -e "${YELLOW}🧹 Cleaning up resources...${NC}"
    
    # Stop any running Gradle processes
    ./gradlew --stop >/dev/null 2>&1 || true
    
    # Force kill any remaining Gradle processes
    local gradle_pids=$(ps aux | grep -i gradle | grep -v grep | awk '{print $2}')
    if [ -n "$gradle_pids" ]; then
        echo "$gradle_pids" | xargs kill -9 2>/dev/null || true
    fi
    
    # Clean Gradle cache to avoid interference
    ./gradlew clean >/dev/null 2>&1 || true
    
    # Give system time to release resources
    sleep 2
    
    echo -e "${GREEN}✅ Resources cleaned${NC}"
}

# Function to update Java configuration
update_java_config() {
    local client_threads=$1
    local rate_limit=$2
    local sdk_threads=$3
    local pool_size=$4
    
    # Backup original file
    cp src/main/java/org/example/SdkQueueSimulationRealSdk.java src/main/java/org/example/SdkQueueSimulationRealSdk.java.bak
    
    # Update all configuration values
    sed -i '' "s/static final int CLIENT_THREADS = [0-9]*;/static final int CLIENT_THREADS = $client_threads;/" src/main/java/org/example/SdkQueueSimulationRealSdk.java
    sed -i '' "s/static final int SDK_DEDICATED_THREADS = [0-9]*;/static final int SDK_DEDICATED_THREADS = $sdk_threads;/" src/main/java/org/example/SdkQueueSimulationRealSdk.java
    sed -i '' "s/static final int CONNECTION_POOL_SIZE = [0-9]*;/static final int CONNECTION_POOL_SIZE = $pool_size;/" src/main/java/org/example/SdkQueueSimulationRealSdk.java
    sed -i '' "s/private static final Semaphore RATE_LIMITER = new Semaphore([0-9]*);/private static final Semaphore RATE_LIMITER = new Semaphore($rate_limit);/" src/main/java/org/example/SdkQueueSimulationRealSdk.java
}

# Test function
run_auto_tune_test() {
    local config=$1
    local test_num=$2
    local total_tests=$3
    
    # Parse configuration
    local client_threads=$(echo "$config" | cut -d',' -f1)
    local rate_limit=$(echo "$config" | cut -d',' -f2)
    local sdk_threads=$(echo "$config" | cut -d',' -f3)
    local pool_size=$(echo "$config" | cut -d',' -f4)
    
    echo -e "${BLUE}[${test_num}/${total_tests}] Testing: CT=${client_threads}, RL=${rate_limit}, SDK=${sdk_threads}, Pool=${pool_size}${NC}"
    
    # Clean resources before each test
    cleanup_resources
    
    # Update configuration
    update_java_config "$client_threads" "$rate_limit" "$sdk_threads" "$pool_size"
    
    # Run the test
    local log_file="$RESULTS_DIR/test_${client_threads}t_${rate_limit}r_${sdk_threads}s_${pool_size}p.log"
    ./gradlew -q run > "$log_file" 2>&1
    
    if [[ $? -eq 0 ]]; then
        # Extract metrics from the output
        local common_avg=$(grep "Average:" "$log_file" | head -1 | awk '{print $2}' | sed 's/ms//')
        local common_throughput=$(grep "📊 Throughput:" "$log_file" | head -1 | awk '{print $3}')
        local dedicated_avg=$(grep "Average:" "$log_file" | tail -1 | awk '{print $2}' | sed 's/ms//')
        local dedicated_throughput=$(grep "📊 Throughput:" "$log_file" | tail -1 | awk '{print $3}')
        
        # Calculate scores for both executors
        if [[ -n "$common_avg" && -n "$common_throughput" && "$common_avg" != "0" ]]; then
            local common_score=$(echo "scale=4; $common_throughput / $common_avg" | bc -l)
            echo "  → CommonPool: Avg=${common_avg}ms, Throughput=${common_throughput} req/s, Score=${common_score}"
            
            # Save to CSV
            echo "$client_threads,$rate_limit,$sdk_threads,$pool_size,CommonPool,$common_avg,$common_throughput,$common_score,SUCCESS" >> "$RESULTS_DIR/results.csv"
            
            # Check if this is the best CommonPool so far
            if (( $(echo "$common_score > $BEST_COMMON_SCORE" | bc -l) )); then
                BEST_COMMON_SCORE=$common_score
                BEST_COMMON_CONFIG="CT=${client_threads}, RL=${rate_limit}, SDK=${sdk_threads}, Pool=${pool_size}"
                BEST_COMMON_DETAILS="Avg=${common_avg}ms, Throughput=${common_throughput}"
                echo -e "    ${GREEN}🏆 New best CommonPool configuration!${NC}"
            fi
        fi
        
        if [[ -n "$dedicated_avg" && -n "$dedicated_throughput" && "$dedicated_avg" != "0" ]]; then
            local dedicated_score=$(echo "scale=4; $dedicated_throughput / $dedicated_avg" | bc -l)
            echo "  → Dedicated: Avg=${dedicated_avg}ms, Throughput=${dedicated_throughput} req/s, Score=${dedicated_score}"
            
            # Save to CSV
            echo "$client_threads,$rate_limit,$sdk_threads,$pool_size,Dedicated,$dedicated_avg,$dedicated_throughput,$dedicated_score,SUCCESS" >> "$RESULTS_DIR/results.csv"
            
            # Check if this is the best Dedicated so far
            if (( $(echo "$dedicated_score > $BEST_DEDICATED_SCORE" | bc -l) )); then
                BEST_DEDICATED_SCORE=$dedicated_score
                BEST_DEDICATED_CONFIG="CT=${client_threads}, RL=${rate_limit}, SDK=${sdk_threads}, Pool=${pool_size}"
                BEST_DEDICATED_DETAILS="Avg=${dedicated_avg}ms, Throughput=${dedicated_throughput}"
                echo -e "    ${GREEN}🏆 New best Dedicated configuration!${NC}"
            fi
        fi
    else
        echo -e "  ${RED}❌ Test failed${NC}"
        echo "$client_threads,$rate_limit,$sdk_threads,$pool_size,CommonPool,0,0,0,FAILED" >> "$RESULTS_DIR/results.csv"
        echo "$client_threads,$rate_limit,$sdk_threads,$pool_size,Dedicated,0,0,0,FAILED" >> "$RESULTS_DIR/results.csv"
    fi
    
    # Restore original configuration
    mv src/main/java/org/example/SdkQueueSimulationRealSdk.java.bak src/main/java/org/example/SdkQueueSimulationRealSdk.java
    
    # Brief pause between tests
    sleep 2
}

# Initialize variables
BEST_COMMON_SCORE=0.0
BEST_COMMON_CONFIG=""
BEST_COMMON_DETAILS=""
BEST_DEDICATED_SCORE=0.0
BEST_DEDICATED_CONFIG=""
BEST_DEDICATED_DETAILS=""

# CSV header
echo "ClientThreads,RateLimit,SdkThreads,PoolSize,Executor,AvgLatency,Throughput,Score,Status" > "$RESULTS_DIR/results.csv"

echo -e "${CYAN}🎯 Auto-Tuning Strategy:${NC}"
echo "  Testing ${#AUTO_TUNE_CONFIGS[@]} optimized configurations"
echo "  Variables: CLIENT_THREADS, RATE_LIMITER, SDK_DEDICATED_THREADS, CONNECTION_POOL_SIZE"
echo "  Estimated time: 45-60 minutes"
echo "  Focus: Finding optimal configuration with comprehensive coverage"
echo ""

# Main testing loop
test_num=0
total_tests=${#AUTO_TUNE_CONFIGS[@]}

for config in "${AUTO_TUNE_CONFIGS[@]}"; do
    test_num=$((test_num + 1))
    run_auto_tune_test "$config" "$test_num" "$total_tests"
done

echo ""
echo -e "${GREEN}🏁 Auto-tuning completed!${NC}"
echo ""

# Generate comprehensive summary report
echo -e "${CYAN}📊 OPTIMIZATION RESULTS${NC}"
echo "========================="
echo ""
echo -e "${GREEN}🏆 BEST COMMONPOOL CONFIGURATION:${NC}"
echo -e "${YELLOW}   Configuration: ${BEST_COMMON_CONFIG}${NC}"
echo -e "${YELLOW}   Best Score: ${BEST_COMMON_SCORE}${NC}"
echo -e "${YELLOW}   Performance: ${BEST_COMMON_DETAILS}${NC}"
echo ""
echo -e "${GREEN}🏆 BEST DEDICATED EXECUTOR CONFIGURATION:${NC}"
echo -e "${YELLOW}   Configuration: ${BEST_DEDICATED_CONFIG}${NC}"
echo -e "${YELLOW}   Best Score: ${BEST_DEDICATED_SCORE}${NC}"
echo -e "${YELLOW}   Performance: ${BEST_DEDICATED_DETAILS}${NC}"
echo ""

# Show top 5 results for each executor
echo -e "${PURPLE}📈 Top 5 CommonPool Configurations:${NC}"
echo "Rank | CT | RL | SDK | Pool | Latency | Throughput | Score"
echo "-----|----|----|-----|------|---------|------------|-------"
grep "CommonPool" "$RESULTS_DIR/results.csv" | sort -t',' -k8 -nr | head -5 | nl | while IFS= read -r line; do
    rank=$(echo "$line" | awk '{print $1}')
    data=$(echo "$line" | sed 's/^[0-9]*[[:space:]]*//')
    ct=$(echo "$data" | cut -d',' -f1)
    rl=$(echo "$data" | cut -d',' -f2)
    sdk=$(echo "$data" | cut -d',' -f3)
    pool=$(echo "$data" | cut -d',' -f4)
    latency=$(echo "$data" | cut -d',' -f6)
    throughput=$(echo "$data" | cut -d',' -f7)
    score=$(echo "$data" | cut -d',' -f8)
    
    printf "%4s | %2s | %2s | %3s | %4s | %7s | %10s | %s\n" "$rank" "$ct" "$rl" "$sdk" "$pool" "$latency" "$throughput" "$score"
done

echo ""
echo -e "${PURPLE}📈 Top 5 Dedicated Executor Configurations:${NC}"
echo "Rank | CT | RL | SDK | Pool | Latency | Throughput | Score"
echo "-----|----|----|-----|------|---------|------------|-------"
grep "Dedicated" "$RESULTS_DIR/results.csv" | sort -t',' -k8 -nr | head -5 | nl | while IFS= read -r line; do
    rank=$(echo "$line" | awk '{print $1}')
    data=$(echo "$line" | sed 's/^[0-9]*[[:space:]]*//')
    ct=$(echo "$data" | cut -d',' -f1)
    rl=$(echo "$data" | cut -d',' -f2)
    sdk=$(echo "$data" | cut -d',' -f3)
    pool=$(echo "$data" | cut -d',' -f4)
    latency=$(echo "$data" | cut -d',' -f6)
    throughput=$(echo "$data" | cut -d',' -f7)
    score=$(echo "$data" | cut -d',' -f8)
    
    printf "%4s | %2s | %2s | %3s | %4s | %7s | %10s | %s\n" "$rank" "$ct" "$rl" "$sdk" "$pool" "$latency" "$throughput" "$score"
done

echo ""
echo -e "${YELLOW}💾 Detailed results saved to:${NC}"
echo "  📊 CSV data: $RESULTS_DIR/results.csv"
echo "  📝 Individual logs: $RESULTS_DIR/test_*.log"
echo ""

# Generate optimal configuration recommendations
echo -e "${CYAN}🔧 OPTIMAL CONFIGURATION RECOMMENDATIONS:${NC}"
echo ""

# Parse best CommonPool config
if [[ "$BEST_COMMON_CONFIG" =~ CT=([0-9]+),\ RL=([0-9]+),\ SDK=([0-9]+),\ Pool=([0-9]+) ]]; then
    ct="${BASH_REMATCH[1]}"
    rl="${BASH_REMATCH[2]}"
    sdk="${BASH_REMATCH[3]}"
    pool="${BASH_REMATCH[4]}"
    
    echo -e "${GREEN}// Best CommonPool Configuration${NC}"
    echo -e "${YELLOW}static final int CLIENT_THREADS = $ct;${NC}"
    echo -e "${YELLOW}static final int SDK_DEDICATED_THREADS = $sdk;${NC}"
    echo -e "${YELLOW}static final int CONNECTION_POOL_SIZE = $pool;${NC}"
    echo -e "${YELLOW}private static final Semaphore RATE_LIMITER = new Semaphore($rl);${NC}"
    echo ""
fi

# Parse best Dedicated config
if [[ "$BEST_DEDICATED_CONFIG" =~ CT=([0-9]+),\ RL=([0-9]+),\ SDK=([0-9]+),\ Pool=([0-9]+) ]]; then
    ct="${BASH_REMATCH[1]}"
    rl="${BASH_REMATCH[2]}"
    sdk="${BASH_REMATCH[3]}"
    pool="${BASH_REMATCH[4]}"
    
    echo -e "${GREEN}// Best Dedicated Executor Configuration${NC}"
    echo -e "${YELLOW}static final int CLIENT_THREADS = $ct;${NC}"
    echo -e "${YELLOW}static final int SDK_DEDICATED_THREADS = $sdk;${NC}"
    echo -e "${YELLOW}static final int CONNECTION_POOL_SIZE = $pool;${NC}"
    echo -e "${YELLOW}private static final Semaphore RATE_LIMITER = new Semaphore($rl);${NC}"
fi

echo ""
echo -e "${CYAN}💡 Key Insights:${NC}"
echo "  1. SDK_DEDICATED_THREADS and CONNECTION_POOL_SIZE significantly impact performance"
echo "  2. Optimal pool size is typically 20-40% larger than rate limit"
echo "  3. SDK threads should usually match or slightly exceed client threads"
echo "  4. Rate limiter remains the primary performance bottleneck"
echo ""

# Save optimal configuration to file
if [[ "$BEST_DEDICATED_CONFIG" =~ CT=([0-9]+),\ RL=([0-9]+),\ SDK=([0-9]+),\ Pool=([0-9]+) ]]; then
    ct="${BASH_REMATCH[1]}"
    rl="${BASH_REMATCH[2]}"
    sdk="${BASH_REMATCH[3]}"
    pool="${BASH_REMATCH[4]}"
    
    echo -e "${YELLOW}💾 Saving optimal configuration to .auto_tune_config...${NC}"
    cat > .auto_tune_config << EOF
# Auto-tuned optimal configuration
# Generated: $(date)
# Best Score: $BEST_DEDICATED_SCORE
CLIENT_THREADS=$ct
SDK_DEDICATED_THREADS=$sdk
CONNECTION_POOL_SIZE=$pool
RATE_LIMITER=$rl
BEST_LATENCY=$BEST_DEDICATED_DETAILS
EOF
    
    echo -e "${GREEN}✅ Configuration saved to .auto_tune_config${NC}"
    
    # Apply configuration to Java file
    echo -e "${YELLOW}🔧 Applying optimal configuration to Java code...${NC}"
    
    # Update Java file with optimal values
    sed -i '' "s/static final int CLIENT_THREADS = [0-9]*;/static final int CLIENT_THREADS = $ct;/" src/main/java/org/example/SdkQueueSimulationRealSdk.java
    sed -i '' "s/static final int SDK_DEDICATED_THREADS = [0-9]*;/static final int SDK_DEDICATED_THREADS = $sdk;/" src/main/java/org/example/SdkQueueSimulationRealSdk.java
    sed -i '' "s/static final int CONNECTION_POOL_SIZE = [0-9]*;/static final int CONNECTION_POOL_SIZE = $pool;/" src/main/java/org/example/SdkQueueSimulationRealSdk.java
    sed -i '' "s/private static final Semaphore RATE_LIMITER = new Semaphore([0-9]*);/private static final Semaphore RATE_LIMITER = new Semaphore($rl);/" src/main/java/org/example/SdkQueueSimulationRealSdk.java
    
    # Update the comment with new performance data
    sed -i '' "s/Best Score: [0-9.]*/Best Score: $BEST_DEDICATED_SCORE/" src/main/java/org/example/SdkQueueSimulationRealSdk.java
    
    echo -e "${GREEN}✅ Java code updated with optimal configuration${NC}"
    echo ""
fi

echo -e "${CYAN}💡 Next steps:${NC}"
echo "  1. Run ./simple_test.sh to verify the optimized configuration"
echo "  2. Check .auto_tune_config for the optimal values"
echo "  3. Monitor performance in production and re-tune if needed"