#include <os/signpost.h>
#include <stdbool.h>
#include <stdint.h>

static inline os_log_t resilient_signpost_log(void) {
    return os_log_create("io.github.santimattius.resilient.tracing", OS_LOG_CATEGORY_POINTS_OF_INTEREST);
}

static inline bool resilient_signpost_enabled(os_log_t log) {
    return log && os_signpost_enabled(log);
}

static inline uint64_t resilient_signpost_begin(os_log_t log, bool caller, uint64_t parent) {
    if (!resilient_signpost_enabled(log)) return 0;
    os_signpost_id_t id = os_signpost_id_generate(log);
    if (id == OS_SIGNPOST_ID_INVALID || id == 0) return 0;
    if (caller) {
        os_signpost_interval_begin(log, id, "resilient.caller", "parent=%{public}llu", (unsigned long long)parent);
    } else {
        os_signpost_interval_begin(log, id, "resilient.shared-work", "parent=%{public}llu", (unsigned long long)parent);
    }
    return id;
}

static inline void resilient_signpost_end(os_log_t log, bool caller, uint64_t id, const char *outcome) {
    if (!resilient_signpost_enabled(log) || !id || id == OS_SIGNPOST_ID_INVALID) return;
    if (caller) {
        os_signpost_interval_end(log, id, "resilient.caller", "outcome=%{public}s", outcome);
    } else {
        os_signpost_interval_end(log, id, "resilient.shared-work", "outcome=%{public}s", outcome);
    }
}

static inline void resilient_signpost_link(os_log_t log, uint64_t caller, uint64_t work) {
    if (!resilient_signpost_enabled(log) || !caller || !work || caller == OS_SIGNPOST_ID_INVALID || work == OS_SIGNPOST_ID_INVALID) return;
    os_signpost_event_emit(log, OS_SIGNPOST_ID_EXCLUSIVE, "resilient.link", "caller=%{public}llu work=%{public}llu", (unsigned long long)caller, (unsigned long long)work);
}
