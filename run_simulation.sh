#!/bin/bash

# Enhanced SDK Simulation Runner
# Runs the updated simulation with rate limiting and comprehensive metrics

echo "🔬 Starting Enhanced SDK Simulation..."
echo "📋 Using dynamic configuration loading and rate limiting"
echo ""

# Check if auto-tune config exists
if [ -f ".auto_tune_config" ]; then
    echo "✅ Auto-tune configuration found:"
    cat .auto_tune_config | sed 's/^/   /'
    echo ""
else
    echo "⚠️  No auto-tune config found - using defaults"
    echo ""
fi

# Compile and run the simulation
echo "🔨 Compiling simulation..."
./gradlew compileJava -q

if [ $? -eq 0 ]; then
    echo "✅ Compilation successful"
    echo ""
    echo "🚀 Running Enhanced SDK Simulation..."
    echo "=" | tr -d '\n' | head -c 80; echo
    
    # Run with timeout to prevent hanging
    timeout 120 ./gradlew run --args="SdkQueueSimulation" -q
    
    exit_code=$?
    echo ""
    echo "=" | tr -d '\n' | head -c 80; echo
    
    if [ $exit_code -eq 0 ]; then
        echo "✅ Simulation completed successfully"
    elif [ $exit_code -eq 124 ]; then
        echo "⏱️  Simulation timed out after 120 seconds"
    else
        echo "❌ Simulation failed with exit code: $exit_code"
    fi
else
    echo "❌ Compilation failed"
    exit 1
fi