#ifndef FLASHNAS_SYNC_H
#define FLASHNAS_SYNC_H
#include <stddef.h>
#include <stdint.h>

// Private ABI v1. Outputs are UTF-8 JSON, freed with tc_free.
// 0 OK; 1 invalid argument; 2 busy; 3 stale handle; 4 engine unavailable;
// 5 control request failed; 6 response too large; 7 unsafe environment.
uint32_t fn_sync_abi_version(void);
// Non-blocking diagnostic enum only; contains no identity or connection material.
// 0 idle, 1 preparing, 2 identity, 3 configuration, 4 database,
// 5 creating services, 6 starting services, 7 API readiness, 8 API boundary,
// 9 ready, 10 closing, 11 start failed.
uint32_t fn_sync_phase(void);
// Bounded sanitized diagnostic counters only; does not acquire the engine lock.
// Caller owns output and releases it with tc_free.
int32_t fn_sync_logs(char **result);
int32_t fn_sync_start(const char *root, size_t size, char **result);
int32_t fn_sync_request(uint64_t handle, const char *json, size_t size, char **result);
int32_t fn_sync_stop(uint64_t handle);
#endif
