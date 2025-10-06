#!/bin/bash
# Simple Test - Runs the current optimal configuration without modifications
# This script DOES NOT change any configuration values

set -e

# Colors for output
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
CYAN='\033[0;36m'
NC='\033[0m' # No Color

echo -e "${CYAN}🧪 Simple Test: Current Optimal Configuration${NC}"
echo "=============================================="

# Load environment variables
if [ -f ".env" ]; then
    source .env
fi

# Check environment variables
if [ -z "$CHECKOUT_DEFAULT_PUBLIC_KEY" ] || [ -z "$CHECKOUT_DEFAULT_SECRET_KEY" ] || [ -z "$CHECKOUT_PROCESSING_CHANNEL_ID" ]; then
    echo -e "${RED}❌ Missing environment variables. Please ensure .env file exists.${NC}"
    exit 1
fi

# Create logs directory
mkdir -p logs

# Get current configuration using the load_config.sh helper
echo -e "${BLUE}📊 Current Configuration:${NC}"
CONFIG_OUTPUT=$(./load_config.sh)
echo "$CONFIG_OUTPUT" | grep -v "^#"

# Extract values for display
CLIENT_THREADS=$(echo "$CONFIG_OUTPUT" | grep "CLIENT_THREADS=" | cut -d'=' -f2)
SDK_THREADS=$(echo "$CONFIG_OUTPUT" | grep "SDK_DEDICATED_THREADS=" | cut -d'=' -f2)
RATE_LIMIT=$(echo "$CONFIG_OUTPUT" | grep "RATE_LIMITER=" | cut -d'=' -f2)
POOL_SIZE=$(echo "$CONFIG_OUTPUT" | grep "CONNECTION_POOL_SIZE=" | cut -d'=' -f2)

echo ""

# Clean Gradle cache
echo -e "${YELLOW}🧹 Cleaning Gradle cache...${NC}"
./gradlew clean >/dev/null 2>&1

# Run the test
TIMESTAMP=$(date +"%Y%m%d_%H%M%S")
LOG_FILE="logs/simple_test_$TIMESTAMP.log"

echo -e "${GREEN}🚀 Running test...${NC}"
echo "💾 Logs will be saved to: $LOG_FILE"
echo ""

./gradlew -q run > "$LOG_FILE" 2>&1

if [[ $? -eq 0 ]]; then
    echo -e "${GREEN}✅ Test completed successfully!${NC}"
    echo ""
    
    # Extract and display key metrics
    echo -e "${CYAN}📈 RESULTS SUMMARY${NC}"
    echo "=================="
    
    # CommonPool results
    echo -e "${BLUE}🟢 CommonPool Executor:${NC}"
    COMMON_AVG=$(grep "Average:" "$LOG_FILE" | head -1 | awk '{print $2}')
    COMMON_THROUGHPUT=$(grep "📊 Throughput:" "$LOG_FILE" | head -1 | awk '{print $3}')
    echo "  Average Latency: $COMMON_AVG"
    echo "  Throughput: $COMMON_THROUGHPUT req/s"
    
    # Dedicated results  
    echo -e "${BLUE}🔵 Dedicated Executor:${NC}"
    DEDICATED_AVG=$(grep "Average:" "$LOG_FILE" | tail -1 | awk '{print $2}')
    DEDICATED_THROUGHPUT=$(grep "📊 Throughput:" "$LOG_FILE" | tail -1 | awk '{print $3}')
    echo "  Average Latency: $DEDICATED_AVG"
    echo "  Throughput: $DEDICATED_THROUGHPUT req/s"
    
    echo ""
    echo -e "${YELLOW}💾 Full details saved to: $LOG_FILE${NC}"
    
else
    echo -e "${RED}❌ Test failed! Check logs: $LOG_FILE${NC}"
    exit 1
fi

echo ""
echo -e "${CYAN}💡 Next steps:${NC}"
echo "  1. Review the full results in $LOG_FILE"
echo "  2. Run ./auto_tune.sh to find optimal configurations"
echo "  3. Configuration will be automatically applied after auto-tuning"