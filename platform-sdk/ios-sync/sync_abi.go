package main

/*
#include <stdint.h>
#include <stdlib.h>
*/
import "C"
import "unsafe"

// C callers own input lifetime until return. Bounded copies are made before use.
func syncInput(ptr *C.char, size C.size_t, limit int) ([]byte, bool) {
	if ptr == nil || uint64(size) == 0 || uint64(size) > uint64(limit) {
		return nil, false
	}
	return C.GoBytes(unsafe.Pointer(ptr), C.int(size)), true
}

//export fn_sync_abi_version
func fn_sync_abi_version() C.uint32_t { return 1 }

//export fn_sync_phase
func fn_sync_phase() C.uint32_t { return C.uint32_t(syncPhase.Load()) }

//export fn_sync_logs
func fn_sync_logs(out **C.char) C.int32_t {
	if out == nil {
		return C.int32_t(syncArgument)
	}
	*out = C.CString(string(drainMobileLogs()))
	return C.int32_t(syncOK)
}

//export fn_sync_start
func fn_sync_start(root *C.char, size C.size_t, out **C.char) C.int32_t {
	if out == nil {
		return C.int32_t(syncArgument)
	}
	*out = nil
	input, ok := syncInput(root, size, 4096)
	if !ok {
		return C.int32_t(syncArgument)
	}
	result, code := startMobileSync(string(input), true)
	if code == syncOK {
		*out = C.CString(string(result))
	}
	return C.int32_t(code)
}

//export fn_sync_request
func fn_sync_request(handle C.uint64_t, request *C.char, size C.size_t, out **C.char) C.int32_t {
	if out == nil {
		return C.int32_t(syncArgument)
	}
	*out = nil
	input, ok := syncInput(request, size, syncMaxPayload)
	if !ok {
		return C.int32_t(syncArgument)
	}
	result, code := requestMobileSync(uint64(handle), input)
	if code == syncOK {
		*out = C.CString(string(result))
	}
	return C.int32_t(code)
}

//export fn_sync_stop
func fn_sync_stop(handle C.uint64_t) C.int32_t { return C.int32_t(stopMobileSync(uint64(handle))) }
