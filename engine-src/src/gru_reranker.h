#pragma once

#include "common.h"

#include <cstddef>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <vector>

namespace sime {

class GruReranker {
public:
    struct CacheStats {
        bool available = false;
        std::uint64_t hits = 0;
        std::uint64_t misses = 0;
        std::uint64_t inference_runs = 0;
        std::uint64_t inference_failures = 0;
        std::uint64_t duplicate_computations = 0;
        std::uint64_t evictions = 0;
        std::size_t entries = 0;
        std::size_t capacity = 2048;

        double HitRate() const {
            const auto requests = hits + misses;
            return requests == 0 ? 0.0
                : static_cast<double>(hits) / static_cast<double>(requests);
        }
    };

    GruReranker();
    ~GruReranker();

    GruReranker(const GruReranker&) = delete;
    GruReranker& operator=(const GruReranker&) = delete;

    bool Load(const std::filesystem::path& directory);
    bool Ready() const;
    float_t Score(const std::vector<TokenID>& tokens, bool t9) const;
    CacheStats GetCacheStats() const;

private:
    class Impl;
    std::unique_ptr<Impl> impl_;
};

} // namespace sime
