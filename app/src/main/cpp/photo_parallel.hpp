#pragma once

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <fstream>
#include <functional>
#include <mutex>
#include <thread>
#include <utility>
#include <vector>

#if defined(__linux__) || defined(__ANDROID__)
#include <pthread.h>
#include <sched.h>
#include <sys/resource.h>
#include <unistd.h>
#endif

namespace nexo {

namespace detail {

inline std::atomic<int32_t>& workerLimitStorage() noexcept {
    static std::atomic<int32_t> limit{0};
    return limit;
}

/**
 * Discovers online CPU core indices sorted descending by cpuinfo_max_freq so
 * worker threads can be pinned to Prime + Gold cores first (e.g., Kryo 670 A78
 * on Snapdragon 778G) before spilling to efficiency A55 cores.
 */
inline std::vector<int32_t> detectCoresSortedBySpeed() {
    std::vector<std::pair<int64_t, int32_t>> freqCores;
#if defined(__linux__) || defined(__ANDROID__)
    const long online = ::sysconf(_SC_NPROCESSORS_ONLN);
    const int32_t count = std::clamp(static_cast<int32_t>(online > 0 ? online : 4), 1, 16);
    for (int32_t cpu = 0; cpu < count; ++cpu) {
        int64_t maxFreq = 0;
        std::ifstream f("/sys/devices/system/cpu/cpu" + std::to_string(cpu) + "/cpufreq/cpuinfo_max_freq");
        if (f) f >> maxFreq;
        freqCores.emplace_back(maxFreq, cpu);
    }
    std::sort(freqCores.begin(), freqCores.end(), [](const auto& a, const auto& b) {
        if (a.first != b.first) return a.first > b.first;
        return a.second > b.second;  // higher CPU IDs are typically big cores on ARM SoCs
    });
#endif
    std::vector<int32_t> out;
    out.reserve(freqCores.size());
    for (const auto& p : freqCores) out.push_back(p.second);
    return out;
}

inline void configureWorkerThreadAffinity(int32_t workerSlot) noexcept {
#if defined(__ANDROID__) || defined(__linux__)
    // Raise priority slightly for interactive processing without starving UI/binder threads.
    ::setpriority(PRIO_PROCESS, 0, -2);
    static const std::vector<int32_t> kSortedCores = detectCoresSortedBySpeed();
    if (!kSortedCores.empty() && workerSlot >= 0) {
        // Assign helper workers round-robin preferring fastest cores first.
        const int32_t targetCpu = kSortedCores[static_cast<size_t>(workerSlot) % kSortedCores.size()];
        cpu_set_t mask;
        CPU_ZERO(&mask);
        CPU_SET(targetCpu, &mask);
        ::sched_setaffinity(0, sizeof(mask), &mask);
    }
#else
    (void)workerSlot;
#endif
}

/**
 * Persistent reusable thread pool across all online CPU cores (up to 8, covering
 * all 1× Prime + 3× Gold + 4× Silver cores on Snapdragon 778G Kryo 670).
 * Uses dynamic atomic work-stealing so fast A78 cores pull more chunks while
 * A55 cores keep contributing instead of creating wave-barrier stalls.
 */
class PersistentPool {
public:
    static PersistentPool& instance() noexcept {
        static PersistentPool pool;
        return pool;
    }

    int32_t capacity() const noexcept {
        return static_cast<int32_t>(workers_.size()) + 1;  // +1 calling thread
    }

    void dispatch(
        int32_t activeWorkers,
        int32_t numChunks,
        const std::function<void(int32_t chunkIdx)>& runChunk) {
        const int32_t helperCount = std::clamp(
            activeWorkers - 1,
            0,
            std::min(static_cast<int32_t>(workers_.size()), numChunks - 1));
        if (helperCount <= 0) {
            for (int32_t c = 0; c < numChunks; ++c) {
                runChunk(c);
            }
            return;
        }

        std::unique_lock<std::mutex> apiLock(dispatchMutex_);
        {
            std::lock_guard<std::mutex> lk(mu_);
            nextChunk_.store(0, std::memory_order_relaxed);
            totalChunks_ = numChunks;
            taskFn_ = &runChunk;
            activeHelpers_ = helperCount;
            remainingHelpers_ = helperCount;
            ++generation_;
        }
        cvStart_.notify_all();

        drainWork();

        std::unique_lock<std::mutex> lk(mu_);
        cvDone_.wait(lk, [this]() { return remainingHelpers_ == 0; });
        taskFn_ = nullptr;
    }

private:
    PersistentPool() {
        const unsigned hw = std::thread::hardware_concurrency();
        const int32_t total = std::clamp(static_cast<int32_t>(hw == 0 ? 4u : hw), 1, 8);
        const int32_t helpers = std::max(0, total - 1);
        workers_.reserve(static_cast<size_t>(helpers));
        for (int32_t id = 0; id < helpers; ++id) {
            workers_.emplace_back([this, id]() {
                configureWorkerThreadAffinity(id + 1);
                workerLoop(id);
            });
        }
    }

    ~PersistentPool() {
        {
            std::lock_guard<std::mutex> lk(mu_);
            stop_ = true;
            ++generation_;
        }
        cvStart_.notify_all();
        for (auto& t : workers_) {
            if (t.joinable()) t.join();
        }
    }

    void drainWork() noexcept {
        const auto* fn = taskFn_;
        const int32_t total = totalChunks_;
        if (!fn) return;
        while (true) {
            const int32_t c = nextChunk_.fetch_add(1, std::memory_order_relaxed);
            if (c >= total) break;
            (*fn)(c);
        }
    }

    void workerLoop(int32_t workerId) {
        uint64_t seenGen = 0;
        while (true) {
            {
                std::unique_lock<std::mutex> lk(mu_);
                cvStart_.wait(lk, [this, &seenGen]() {
                    return stop_ || generation_ != seenGen;
                });
                if (stop_) return;
                seenGen = generation_;
                if (workerId >= activeHelpers_) {
                    continue;
                }
            }

            drainWork();

            {
                std::lock_guard<std::mutex> lk(mu_);
                if (--remainingHelpers_ == 0) {
                    cvDone_.notify_one();
                }
            }
        }
    }

    std::mutex dispatchMutex_;
    std::mutex mu_;
    std::condition_variable cvStart_;
    std::condition_variable cvDone_;
    std::vector<std::thread> workers_;

    bool stop_ = false;
    uint64_t generation_ = 0;
    int32_t activeHelpers_ = 0;
    int32_t remainingHelpers_ = 0;
    int32_t totalChunks_ = 0;
    std::atomic<int32_t> nextChunk_{0};
    const std::function<void(int32_t)>* taskFn_ = nullptr;
};

}  // namespace detail

inline void setWorkerLimit(int32_t limit) noexcept {
    const int32_t clamped = (limit <= 0) ? 0 : std::clamp(limit, 1, 8);
    detail::workerLimitStorage().store(clamped, std::memory_order_relaxed);
}

inline int32_t getWorkerLimit() noexcept {
    const int32_t configured = detail::workerLimitStorage().load(std::memory_order_relaxed);
    if (configured > 0) return configured;
    const unsigned hw = std::thread::hardware_concurrency();
    return std::clamp(static_cast<int32_t>(hw == 0 ? 4u : hw), 1, 8);
}

inline int32_t getBigCoreCount() noexcept {
#if defined(__linux__) || defined(__ANDROID__)
    const auto cores = detail::detectCoresSortedBySpeed();
    if (cores.size() <= 4) return std::max(1, static_cast<int32_t>(cores.size()));
    int64_t maxFreq = 0;
    std::ifstream f("/sys/devices/system/cpu/cpu" + std::to_string(cores.front()) + "/cpufreq/cpuinfo_max_freq");
    if (f) f >> maxFreq;
    if (maxFreq <= 0) return std::clamp(static_cast<int32_t>(cores.size() / 2), 2, 4);
    int32_t big = 0;
    for (int32_t cpu : cores) {
        int64_t freq = 0;
        std::ifstream cf("/sys/devices/system/cpu/cpu" + std::to_string(cpu) + "/cpufreq/cpuinfo_max_freq");
        if (cf) cf >> freq;
        if (freq >= (maxFreq * 75) / 100) ++big;
    }
    return std::clamp(big, 1, static_cast<int32_t>(cores.size()));
#else
    return std::clamp(getWorkerLimit() / 2, 1, 4);
#endif
}

template <typename ChunkFn>
inline bool parallelRowWaves(
    int32_t totalRows,
    int32_t chunkRows,
    const std::function<bool()>& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress,
    int32_t progressOffset,
    int32_t progressTotal,
    ChunkFn&& work) {
    if (totalRows <= 0) return true;
    const int32_t safeChunk = std::max(1, chunkRows);
    const int32_t numChunks = (totalRows + safeChunk - 1) / safeChunk;
    const int32_t workers = std::min(getWorkerLimit(), numChunks);

    if (!isCancelled && !onProgress) {
        std::function<void(int32_t)> task = [&](int32_t c) {
            const int32_t start = c * safeChunk;
            const int32_t end = std::min(totalRows, start + safeChunk);
            work(start, end);
        };
        detail::PersistentPool::instance().dispatch(workers, numChunks, task);
        return true;
    }

    const int32_t waveSize = std::max(workers * 2, 1);
    int32_t base = 0;
    while (base < numChunks) {
        if (isCancelled && isCancelled()) return false;
        const int32_t count = std::min(waveSize, numChunks - base);
        std::function<void(int32_t)> task = [&](int32_t localIdx) {
            const int32_t c = base + localIdx;
            const int32_t start = c * safeChunk;
            const int32_t end = std::min(totalRows, start + safeChunk);
            work(start, end);
        };
        detail::PersistentPool::instance().dispatch(std::min(workers, count), count, task);
        base += count;
        if (onProgress) onProgress(progressOffset + base, progressTotal);
    }
    return true;
}

}  // namespace nexo
