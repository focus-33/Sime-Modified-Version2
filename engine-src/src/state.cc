#include "state.h"

#include <algorithm>
#include <cmath>
#include <limits>

#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace sime {

State::State(float_t score,
             std::size_t now,
             Scorer::Pos pos,
             const State* backtrace_state,
             TokenID backtrace_token,
             const char* backtrace_pieces,
             std::int32_t backtrace_user)
    : score(score),
      beam_score(score),
      now(now),
      pos(pos),
      backtrace_state(backtrace_state),
      backtrace_token(backtrace_token),
      backtrace_pieces(backtrace_pieces),
      backtrace_user(backtrace_user) {}

TopStates::TopStates(std::size_t size)
    : size_(size) {}

bool TopStates::Push(const State& state) {
    if (size_ == 0) {
        return false;
    }
    const auto worse_priority = [](const State& a, const State& b) {
        return a.beam_score < b.beam_score;
    };
    if (heap_.size() >= size_) {
        if (heap_.front().beam_score < state.beam_score) {
            return false;
        }
        std::pop_heap(heap_.begin(), heap_.end(), worse_priority);
        heap_.pop_back();
    }
    heap_.push_back(state);
    std::push_heap(heap_.begin(), heap_.end(), worse_priority);
    return true;
}

void TopStates::Pop() {
    if (heap_.empty()) {
        return;
    }
    std::pop_heap(heap_.begin(), heap_.end(),
        [](const State& a, const State& b) { return a.beam_score < b.beam_score; });
    heap_.pop_back();
}

bool TopStates::Remove(const State* state) {
    if (state == nullptr) {
        return false;
    }
    const auto it = std::find_if(heap_.begin(), heap_.end(),
        [state](const State& candidate) { return &candidate == state; });
    if (it == heap_.end()) {
        return false;
    }
    heap_.erase(it);
    std::make_heap(heap_.begin(), heap_.end(),
        [](const State& a, const State& b) { return a.beam_score < b.beam_score; });
    return true;
}

NetStates::NetStates() = default;

bool NetStates::GetGlobalCutoff(float_t& score) const {
    if (top_score_.empty()) return false;
    score = top_score_.front().first;
    return true;
}

void NetStates::Clear() {
    pos_map_.clear();
    top_score_.clear();
    state_size_ = 0;
}

std::vector<State> NetStates::GetStates() const {
    std::vector<State> result;
    for (const auto& pair : pos_map_) {
        result.insert(result.end(), pair.second.begin(), pair.second.end());
    }
    std::sort(result.begin(), result.end(),
        [](const State& a, const State& b) { return a.score < b.score; });
    return result;
}

void NetStates::Insert(const State& state) {
#ifdef __ANDROID__
    // Track the target "万径" state throughout subsequent inserts, not only
    // during its own insertion. It may later be replaced by the local bucket
    // TopStates heap or removed by the global beam.
    const auto is_target_wan_jing = [](const State& candidate) {
        return candidate.now == 7 && candidate.backtrace_token == 66902
            && candidate.backtrace_state != nullptr
            && candidate.backtrace_state->now == 3
            && candidate.backtrace_state->backtrace_token == 130576;
    };
    const bool trace_wan_jing = is_target_wan_jing(state);
    const std::size_t trace_state_size_before = state_size_;
    std::size_t trace_bucket_size_before = 0;
    float_t trace_bucket_worst_before = 0.0;
    bool trace_bucket_found = false;
    std::size_t trace_global_evictions = 0;
    bool trace_candidate_evicted = false;
#endif
    auto it = pos_map_.find(state.pos);
    bool inserted = false;
#ifdef __ANDROID__
    if (trace_wan_jing && it != pos_map_.end()) {
        trace_bucket_found = true;
        trace_bucket_size_before = it->second.Size();
        if (trace_bucket_size_before != 0) {
            trace_bucket_worst_before = it->second.Top().beam_score;
        }
    }
#endif

    bool trace_target_was_in_bucket = false;
#ifdef __ANDROID__
    if (it != pos_map_.end()) {
        for (const auto& existing : it->second) {
            if (is_target_wan_jing(existing)) {
                trace_target_was_in_bucket = true;
                break;
            }
        }
    }
#endif
    bool state_count_increased = false;
    if (it == pos_map_.end()) {
        auto [emp_it, ok] = pos_map_.emplace(state.pos, TopStates(max_top_));
        (void)ok;
        emp_it->second.pos = state.pos;
        const std::size_t bucket_size_before = emp_it->second.Size();
        inserted = emp_it->second.Push(state);
        state_count_increased =
            inserted && emp_it->second.Size() > bucket_size_before;
        PushScoreHeap(state.beam_score, &emp_it->second);
    } else {
        TopStates& bucket = it->second;
        const std::size_t bucket_size_before = bucket.Size();
        inserted = bucket.Push(state);
        state_count_increased =
            inserted && bucket.Size() > bucket_size_before;
        if (inserted && bucket.heap_idx < top_score_.size() &&
            top_score_[bucket.heap_idx].second == &bucket) {
            // The bucket's worst score may change after an insertion or
            // replacement. Refresh the cached key before restoring the heap.
            const std::size_t heap_index = bucket.heap_idx;
            const float_t old_worst_score = top_score_[heap_index].first;
            const float_t new_worst_score = bucket.Top().beam_score;
            top_score_[heap_index].first = new_worst_score;
            // top_score_ is a max-heap: a worse (larger) bucket score
            // must move upward; a better (smaller) score must move down.
            if (new_worst_score > old_worst_score) {
                AdjustUp(heap_index);
            } else if (new_worst_score < old_worst_score) {
                AdjustDown(heap_index);
            }
        }
    }

    // A full bucket may replace its worst item without changing its size.
    // Count only real growth; otherwise global pruning overestimates the
    // number of retained states and discards valid beam paths prematurely.
    if (state_count_increased) {
        ++state_size_;
    }

    while (state_size_ > max_states_ && !top_score_.empty()) {
        // T9 paths at different input offsets are not interchangeable:
        // preserve at least one live state for every offset while another
        // offset has redundant states available for global pruning.
        std::size_t worst_index = 0;
        if (preserve_columns_) {
            std::map<std::size_t, std::size_t> states_per_column;
            for (const auto& entry : pos_map_) {
                for (const auto& candidate : entry.second) {
                    ++states_per_column[candidate.now];
                }
            }

            // Search every state, not only each bucket's heap root. A bucket
            // may contain a removable duplicate-column state below its root;
            // ignoring it can incorrectly fall back to evicting a unique path.
            TopStates* selected_bucket = nullptr;
            const State* selected_state = nullptr;
            float_t selected_score =
                -std::numeric_limits<float_t>::infinity();
            for (auto& entry : pos_map_) {
                TopStates& bucket = entry.second;
                for (const auto& candidate : bucket) {
                    const auto count = states_per_column.find(candidate.now);
                    if (count != states_per_column.end() && count->second > 1
                            && (!selected_state || candidate.beam_score > selected_score)) {
                        selected_bucket = &bucket;
                        selected_state = &candidate;
                        selected_score = candidate.beam_score;
                    }
                }
            }

            if (selected_bucket != nullptr && selected_state != nullptr) {
                const State evicted = *selected_state;
                const bool removed_bucket_top = selected_state == &selected_bucket->Top();
                const std::size_t bucket_heap_index = selected_bucket->heap_idx;
                const float_t old_bucket_worst =
                    top_score_[bucket_heap_index].first;
                selected_bucket->Remove(selected_state);

#ifdef __ANDROID__
                if (trace_wan_jing || is_target_wan_jing(evicted)) {
                    __android_log_print(ANDROID_LOG_INFO, "SimeBeamTrace",
                        "wan_jing_column_prune selected_now=%zu selected_score=%.5f "
                        "selected_target=%d removed_bucket_top=%d bucket_size=%zu",
                        evicted.now, static_cast<double>(evicted.score),
                        is_target_wan_jing(evicted) ? 1 : 0,
                        removed_bucket_top ? 1 : 0, selected_bucket->Size());
                }
                if (is_target_wan_jing(evicted)) {
                    __android_log_print(ANDROID_LOG_INFO, "SimeBeamTrace",
                        "wan_jing_evicted stage=column_duplicate now=%zu score=%.5f",
                        evicted.now, static_cast<double>(evicted.score));
                }
#endif
                if (selected_bucket->Size() == 0) {
                    const Scorer::Pos pos = selected_bucket->pos;
                    top_score_[bucket_heap_index] = top_score_.back();
                    top_score_.pop_back();
                    if (bucket_heap_index < top_score_.size()) {
                        RefreshTopIndex(bucket_heap_index);
                        if (bucket_heap_index > 0
                                && top_score_[(bucket_heap_index - 1) / 2].first
                                    < top_score_[bucket_heap_index].first) {
                            AdjustUp(bucket_heap_index);
                        } else {
                            AdjustDown(bucket_heap_index);
                        }
                    }
                    pos_map_.erase(pos);
                } else if (removed_bucket_top) {
                    top_score_[bucket_heap_index].first = selected_bucket->Top().beam_score;
                    if (top_score_[bucket_heap_index].first > old_bucket_worst) {
                        AdjustUp(bucket_heap_index);
                    } else if (top_score_[bucket_heap_index].first < old_bucket_worst) {
                        AdjustDown(bucket_heap_index);
                    }
                }
                --state_size_;
                continue;
            }
        }
        TopStates* worst = top_score_[worst_index].second;

        // If the just-updated bucket contains the newly inserted state, do not
        // evict that bucket solely because it ties for the worst global score.
        // On an exact tie, prefer another bucket so equal-scoring paths in the
        // active insertion bucket get one additional opportunity to survive.
        auto candidate_it = pos_map_.find(state.pos);
        TopStates* candidate_bucket =
            candidate_it == pos_map_.end() ? nullptr : &candidate_it->second;
        bool trace_tie_protection_applied = false;
#ifdef __ANDROID__
        if (trace_wan_jing || is_target_wan_jing(worst->Top())) {
            const float_t root_score = top_score_.front().first;
            const float_t candidate_score =
                candidate_bucket != nullptr && candidate_bucket->Size() != 0
                    ? candidate_bucket->Top().beam_score : 0.0;
            std::size_t exact_ties = 0;
            std::size_t near_ties = 0;
            for (const auto& entry : top_score_) {
                const float_t delta = std::fabs(entry.first - root_score);
                if (entry.first == root_score) ++exact_ties;
                if (delta <= 0.00001) ++near_ties;
            }
            __android_log_print(ANDROID_LOG_INFO, "SimeBeamTrace",
                "wan_jing_heap_before incoming_target=%d root_target=%d "
                "candidate_is_root=%d root_score=%.9g candidate_score=%.9g "
                "exact_ties=%zu near_ties_1e5=%zu heap_size=%zu",
                trace_wan_jing ? 1 : 0,
                is_target_wan_jing(worst->Top()) ? 1 : 0,
                worst == candidate_bucket ? 1 : 0,
                static_cast<double>(root_score),
                static_cast<double>(candidate_score),
                exact_ties, near_ties, top_score_.size());
        }
#endif
        if (worst_index == 0 && worst == candidate_bucket &&
            top_score_.size() > 1) {
            const float_t worst_score = top_score_.front().first;
            bool has_alternate_tie = false;
            for (std::size_t i = 1; i < top_score_.size(); ++i) {
                if (top_score_[i].first == worst_score &&
                    top_score_[i].second != candidate_bucket) {
                    has_alternate_tie = true;
                    break;
                }
            }
            if (has_alternate_tie) {
                trace_tie_protection_applied = true;
                // Rebuild with a temporary tie-break: the current insertion
                // bucket sorts behind other buckets at the same worst score.
                // Rebuilding preserves the heap invariant and cached indices.
                std::make_heap(top_score_.begin(), top_score_.end(),
                    [candidate_bucket](const auto& left, const auto& right) {
                        if (left.first != right.first) {
                            return left.first < right.first;
                        }
                        return left.second == candidate_bucket &&
                               right.second != candidate_bucket;
                    });
                for (std::size_t i = 0; i < top_score_.size(); ++i) {
                    RefreshTopIndex(i);
                }
                worst = top_score_.front().second;
            }
        }
#ifdef __ANDROID__
        if (trace_wan_jing || is_target_wan_jing(worst->Top())) {
            __android_log_print(ANDROID_LOG_INFO, "SimeBeamTrace",
                "wan_jing_heap_decision protection_applied=%d "
                "evict_target=%d selected_score=%.9g",
                trace_tie_protection_applied ? 1 : 0,
                is_target_wan_jing(worst->Top()) ? 1 : 0,
                static_cast<double>(top_score_.front().first));
        }
        {
            const State& popped = worst->Top();
            if (is_target_wan_jing(popped)) {
                __android_log_print(ANDROID_LOG_INFO, "SimeBeamTrace",
                    "wan_jing_evicted stage=global incoming_now=%zu incoming_token=%u "
                    "incoming_score=%.5f evicted_score=%.5f state_count=%zu max_states=%zu",
                    state.now, static_cast<unsigned>(state.backtrace_token),
                    static_cast<double>(state.score),
                    static_cast<double>(popped.score), state_size_, max_states_);
            }
            if (trace_wan_jing) {
                ++trace_global_evictions;
                if (popped.now == state.now
                        && popped.backtrace_state == state.backtrace_state
                        && popped.backtrace_token == state.backtrace_token) {
                    trace_candidate_evicted = true;
                }
            }
        }
#endif
        const float_t old_worst_score = top_score_[worst_index].first;
        worst->Pop();
        if (worst->Size() == 0) {
            const Scorer::Pos pos = worst->pos;
            top_score_[worst_index] = top_score_.back();
            top_score_.pop_back();
            if (worst_index < top_score_.size()) {
                RefreshTopIndex(worst_index);
                if (worst_index > 0
                        && top_score_[(worst_index - 1) / 2].first
                            < top_score_[worst_index].first) {
                    AdjustUp(worst_index);
                } else {
                    AdjustDown(worst_index);
                }
            }
            pos_map_.erase(pos);
        } else {
            top_score_[worst_index].first = worst->Top().beam_score;
            if (top_score_[worst_index].first > old_worst_score) {
                AdjustUp(worst_index);
            } else if (top_score_[worst_index].first < old_worst_score) {
                AdjustDown(worst_index);
            }
        }
        --state_size_;
    }
#ifdef __ANDROID__
    {
        bool target_present_in_bucket = false;
        const auto target_bucket_after = pos_map_.find(state.pos);
        if (target_bucket_after != pos_map_.end()) {
            for (const auto& retained : target_bucket_after->second) {
                if (is_target_wan_jing(retained)) {
                    target_present_in_bucket = true;
                    break;
                }
            }
        }
        if (trace_target_was_in_bucket && !target_present_in_bucket) {
            __android_log_print(ANDROID_LOG_INFO, "SimeBeamTrace",
                "wan_jing_evicted stage=local_bucket incoming_now=%zu incoming_token=%u "
                "incoming_score=%.5f bucket_size=%zu max_top=%zu",
                state.now, static_cast<unsigned>(state.backtrace_token),
                static_cast<double>(state.score),
                target_bucket_after == pos_map_.end() ? 0 : target_bucket_after->second.Size(),
                max_top_);
        }
    }
    if (trace_wan_jing) {
        bool present = false;
        const auto target_bucket = pos_map_.find(state.pos);
        if (target_bucket != pos_map_.end()) {
            for (const auto& retained : target_bucket->second) {
                if (retained.now == state.now
                        && retained.backtrace_state == state.backtrace_state
                        && retained.backtrace_token == state.backtrace_token) {
                    present = true;
                    break;
                }
            }
        }
        __android_log_print(ANDROID_LOG_INFO, "SimeBeamTrace",
            "wan_jing_netstates bucket_found=%d bucket_before=%zu "
            "bucket_worst_before=%.5f max_top=%zu candidate_score=%.5f "
            "push=%d state_before=%zu state_after=%zu global_evictions=%zu "
            "candidate_evicted=%d present=%d",
            trace_bucket_found ? 1 : 0, trace_bucket_size_before,
            static_cast<double>(trace_bucket_worst_before), max_top_,
            static_cast<double>(state.score), inserted ? 1 : 0,
            trace_state_size_before, state_size_, trace_global_evictions,
            trace_candidate_evicted ? 1 : 0, present ? 1 : 0);
    }
#endif
}

void NetStates::PushScoreHeap(float_t score, TopStates* bucket) {
    top_score_.emplace_back(score, bucket);
    AdjustUp(top_score_.size() - 1);
}

void NetStates::PopScoreHeap() {
    if (top_score_.empty()) {
        return;
    }
    top_score_.front() = top_score_.back();
    top_score_.pop_back();
    if (!top_score_.empty()) {
        RefreshTopIndex(0);
        AdjustDown(0);
    }
}

void NetStates::RefreshTopIndex(std::size_t index) {
    if (index >= top_score_.size()) {
        return;
    }
    top_score_[index].second->heap_idx = index;
}

void NetStates::AdjustUp(std::size_t node) {
    while (node > 0) {
        std::size_t parent = (node - 1) / 2;
        if (top_score_[parent].first < top_score_[node].first) {
            std::swap(top_score_[parent], top_score_[node]);
            RefreshTopIndex(parent);
            node = parent;
        } else {
            break;
        }
    }
    RefreshTopIndex(node);
}

void NetStates::AdjustDown(std::size_t node) {
    std::size_t left = node * 2 + 1;
    while (left < top_score_.size()) {
        std::size_t child = node;
        if (top_score_[child].first < top_score_[left].first) {
            child = left;
        }
        std::size_t right = left + 1;
        if (right < top_score_.size() &&
            top_score_[child].first < top_score_[right].first) {
            child = right;
        }
        if (child == node) {
            break;
        }
        std::swap(top_score_[node], top_score_[child]);
        RefreshTopIndex(child);
        node = child;
        left = node * 2 + 1;
    }
    RefreshTopIndex(node);
}

NetStates::iterator NetStates::begin() {
    return iterator(pos_map_.begin(), pos_map_.end());
}

NetStates::iterator NetStates::end() {
    return iterator(pos_map_.end(), pos_map_.end());
}

NetStates::iterator::iterator(PosMap::iterator outer,
                              PosMap::iterator outer_end)
    : outer_(outer), outer_end_(outer_end) {
    if (outer_ != outer_end_) {
        inner_ = outer_->second.begin();
        SkipEmpty();
    }
}

void NetStates::iterator::SkipEmpty() {
    while (outer_ != outer_end_ && outer_->second.begin() == outer_->second.end()) {
        ++outer_;
        if (outer_ != outer_end_) {
            inner_ = outer_->second.begin();
        }
    }
}

NetStates::iterator& NetStates::iterator::operator++() {
    if (outer_ == outer_end_) {
        return *this;
    }
    ++inner_;
    if (inner_ == outer_->second.end()) {
        ++outer_;
        if (outer_ != outer_end_) {
            inner_ = outer_->second.begin();
            SkipEmpty();
        }
    }
    return *this;
}

bool NetStates::iterator::operator!=(const iterator& rhs) const {
    if (outer_ == outer_end_ && rhs.outer_ == rhs.outer_end_) {
        return false;
    }
    return outer_ != rhs.outer_ || (outer_ != outer_end_ && inner_ != rhs.inner_);
}

State& NetStates::iterator::operator*() const {
    return *inner_;
}

State* NetStates::iterator::operator->() const {
    return inner_.operator->();
}

} // namespace sime
