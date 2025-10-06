#!/bin/bash
# Run Full Test - Complete automated testing sequence
# 1. Test current config → 2. Auto-tune → 3. Test optimized config

set -e

# Colors for output
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
PURPLE='\033[0;35m'
CYAN='\033[0;36m'
NC='\033[0m' # No Color

echo -e "${CYAN}🎯 FULL AUTOMATED TEST SEQUENCE${NC}"
echo "=================================="
echo ""

# Check environment variables
if [ -z "$CHECKOUT_DEFAULT_PUBLIC_KEY" ] || [ -z "$CHECKOUT_DEFAULT_SECRET_KEY" ] || [ -z "$CHECKOUT_PROCESSING_CHANNEL_ID" ]; then
    echo -e "${RED}❌ Missing environment variables. Please ensure .env file exists.${NC}"
    exit 1
fi

# Step 1: Initial simple test
echo -e "${BLUE}📊 STEP 1: Testing Current Configuration${NC}"
echo "========================================"
echo ""

if ./simple_test.sh; then
    echo -e "${GREEN}✅ Step 1 completed successfully${NC}"
    echo ""
else
    echo -e "${RED}❌ Step 1 failed - Current configuration test failed${NC}"
    exit 1
fi

# Step 2: Auto-tuner optimization
echo -e "${BLUE}🔧 STEP 2: Auto-Tuning Optimization${NC}"
echo "==================================="
echo -e "${YELLOW}🚀 Starting auto-tuning to find optimal configuration...${NC}"
echo -e "${YELLOW}This will take 45-60 minutes and will automatically apply the best settings.${NC}"
echo ""

AUTO_TUNE_START=$(date +%s)

if ./auto_tune.sh; then
    AUTO_TUNE_END=$(date +%s)
    AUTO_TUNE_DURATION=$((AUTO_TUNE_END - AUTO_TUNE_START))
    AUTO_TUNE_MINUTES=$((AUTO_TUNE_DURATION / 60))
    echo -e "${GREEN}✅ Step 2 completed successfully in ${AUTO_TUNE_MINUTES} minutes${NC}"
    echo -e "${GREEN}✅ Optimal configuration automatically applied${NC}"
    echo ""
else
    echo -e "${RED}❌ Step 2 failed - Auto-tuning failed${NC}"
    exit 1
fi

# Step 3: Test optimized configuration
echo -e "${BLUE}📊 STEP 3: Testing Optimized Configuration${NC}"
echo "=========================================="
echo ""

if ./simple_test.sh; then
    echo -e "${GREEN}✅ Step 3 completed successfully${NC}"
    echo ""
else
    echo -e "${RED}❌ Step 3 failed - Optimized configuration test failed${NC}"
    exit 1
fi

# All tests passed - show summary
echo -e "${GREEN}🎉 ALL TESTS COMPLETED SUCCESSFULLY! 🎉${NC}"
echo "========================================"
echo ""

# Extract final configuration using load_config.sh
CONFIG_OUTPUT=$(./load_config.sh)
CLIENT_THREADS=$(echo "$CONFIG_OUTPUT" | grep "CLIENT_THREADS=" | cut -d'=' -f2)
SDK_THREADS=$(echo "$CONFIG_OUTPUT" | grep "SDK_DEDICATED_THREADS=" | cut -d'=' -f2)
RATE_LIMIT=$(echo "$CONFIG_OUTPUT" | grep "RATE_LIMITER=" | cut -d'=' -f2)
POOL_SIZE=$(echo "$CONFIG_OUTPUT" | grep "CONNECTION_POOL_SIZE=" | cut -d'=' -f2)

echo -e "${CYAN}🏆 FINAL OPTIMIZED CONFIGURATION:${NC}"
echo "  CLIENT_THREADS: $CLIENT_THREADS"
echo "  SDK_DEDICATED_THREADS: $SDK_THREADS"  
echo "  RATE_LIMITER: $RATE_LIMIT"
echo "  CONNECTION_POOL_SIZE: $POOL_SIZE"
echo ""

# Get latest results
LATEST_LOG=$(ls -t logs/auto_tune_results_*/results.csv 2>/dev/null | head -1)
if [[ -n "$LATEST_LOG" ]]; then
    BEST_DEDICATED=$(grep "Dedicated" "$LATEST_LOG" | sort -t',' -k8 -nr | head -1)
    if [[ -n "$BEST_DEDICATED" ]]; then
        BEST_LATENCY=$(echo "$BEST_DEDICATED" | cut -d',' -f6)
        BEST_THROUGHPUT=$(echo "$BEST_DEDICATED" | cut -d',' -f7)
        BEST_SCORE=$(echo "$BEST_DEDICATED" | cut -d',' -f8)
        
        echo -e "${CYAN}📈 BEST PERFORMANCE ACHIEVED:${NC}"
        echo "  Average Latency: ${BEST_LATENCY}ms"
        echo "  Throughput: ${BEST_THROUGHPUT} req/s"
        echo "  Performance Score: ${BEST_SCORE}"
        echo ""
    fi
fi

echo -e "${YELLOW}💾 All logs saved in: logs/${NC}"
echo -e "${YELLOW}📊 Auto-tune results: logs/auto_tune_results_*/${NC}"
echo -e "${YELLOW}🧪 Test logs: logs/simple_test_*${NC}"
echo -e "${YELLOW}⚙️ Configuration file: .auto_tune_config${NC}"
echo ""

echo -e "${PURPLE}🚀 READY FOR PRODUCTION!${NC}"
echo "Your Checkout SDK latency comparison is now optimized and ready to use."
echo ""

echo -e "${GREEN}🎉 COMPLETE AUTOMATED TEST SEQUENCE FINISHED SUCCESSFULLY! 🎉${NC}"