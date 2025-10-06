#!/bin/bash
# Configuration loader - loads auto-tuned values if available
# This script can be called from Java or other scripts

CONFIG_FILE=".auto_tune_config"

if [ -f "$CONFIG_FILE" ]; then
    echo "# Loading auto-tuned configuration from $CONFIG_FILE"
    source "$CONFIG_FILE"
    
    echo "CLIENT_THREADS=$CLIENT_THREADS"
    echo "SDK_DEDICATED_THREADS=$SDK_DEDICATED_THREADS"
    echo "CONNECTION_POOL_SIZE=$CONNECTION_POOL_SIZE"
    echo "RATE_LIMITER=$RATE_LIMITER"
else
    echo "# No auto-tuned configuration found, using defaults"
    echo "CLIENT_THREADS=30"
    echo "SDK_DEDICATED_THREADS=30"
    echo "CONNECTION_POOL_SIZE=40"
    echo "RATE_LIMITER=35"
fi