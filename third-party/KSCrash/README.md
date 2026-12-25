# KSCrash recording subset 2.6.1

Source: https://github.com/kstenerud/KSCrash, tag 2.6.1 (c3882b4). MIT license retained in LICENSE. UPSTREAM.json lists the downloaded archive SHA256 and original hashes for every retained upstream source file.

Only KSCrashCore, KSCrashRecordingCore and KSCrashRecording are retained. Package.swift is a reduced local package manifest; no sinks, upload modules, UI, profiler or optional monitoring products are included. Changes to upstream source are fully recorded in minimal-capture.patch: RECALQUERA_MINIMAL_CAPTURE permits using only the explicitly selected crash detectors and bypasses previous-run inference. This avoids mandatory system/lifecycle/user/resource sidecar files. Exception interception and stack walking are unchanged. KSLogger_Level=0 disables internal text logging in the recording and core targets; C++ sources use the upstream error-only default and no C++ exception detector is enabled.

NativeCrashCapture supplies a callback that suppresses default reports and writes only the approved technical fields. Do not switch the product back to unmodified upstream package resolution without rerunning privacy and real-crash acceptance: upstream enables infrastructure monitors regardless of the requested detector mask.

Update requires checking internal MonitorContext ABI, patch applicability, upstream hashes, license, capture/forwarding behavior and CRASH-LOCAL-12. The two modified code branches are compiled only under the explicit adapter define. Test artifacts and full upstream archive remain in ignored local runs, not this source directory.
