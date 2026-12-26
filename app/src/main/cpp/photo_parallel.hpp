#pragma once

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <functional>
#include <mutex>
#include <thread>
#include <vector>

namespace nexo {

namespace detail {

inline std::atomic<int32_t>& workerLimitStorage() noexcept {
    static std::atomic<int32_t> limit{0};
    return limit;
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

        // Only one pipeline runs at a time on the calling thread; lock serializes safely if reused.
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

        // Calling thread participates in dynamic work-stealing immediately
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
            workers_.emplace_back([this, id]() { workerLoop(id); });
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

/**
 * Sets maximum worker threads (1..8). Pass 0 to saturate ALL online CPU cores (default max throughput).
 */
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

/**
 * Dynamic work-stealing parallel row loop over a persistent thread pool.
 * Progress and cancellation callbacks run safely on the calling thread.
 */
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

    // Batch dynamic work-stealing waves only when progress/cancellation hooks are requested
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
