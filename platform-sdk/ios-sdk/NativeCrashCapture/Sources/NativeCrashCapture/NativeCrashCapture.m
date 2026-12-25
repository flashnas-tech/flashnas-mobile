#import "NativeCrashCapture.h"
@import KSCrashRecording;
@import KSCrashRecordingCore;
#include <KSStackCursor_MachineContext.h>
#include <KSDynamicLinker.h>
#include <KSCrashMonitorContext.h>
#include <stdatomic.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <time.h>

// Pin KSCrash: MonitorContext is an upstream internal ABI. Re-audit on upgrades.
typedef struct { uint8_t uuid[16]; uint64_t offset; } NativeFrame;
typedef struct {
    uint32_t magic, version;
    uint64_t occurredAtMs;
    int32_t signal, machType;
    uint32_t count, reserved;
    NativeFrame frames[128];
} NativeRecord;
static int pendingFD = -1;
static atomic_flag writing = ATOMIC_FLAG_INIT;
static NativeRecord record;
static BOOL installed;

static void capture(KSCrash_ExceptionHandlingPlan *plan, const KSCrash_MonitorContext *context) {
    // Always suppress the upstream full report, including re-crash paths.
    plan->shouldWriteReport = false;
    if (!plan->isFatal || plan->isCleanExit || plan->crashedDuringExceptionHandling || pendingFD < 0) return;
    if (atomic_flag_test_and_set_explicit(&writing, memory_order_relaxed)) return;
    // Static zeroed storage, no Foundation/Kotlin/locks/allocations in the callback.
    record.magic = 0x52435143; record.version = 1;
    struct timespec now;
    if (clock_gettime(CLOCK_REALTIME, &now) == 0) record.occurredAtMs = (uint64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000;
    record.signal = context->signal.signum; record.machType = context->mach.type;
    KSStackCursor cursor;
    if (context->exceptionStackCursor || context->stackCursor) {
        cursor = *(KSStackCursor *)(context->exceptionStackCursor ?: context->stackCursor);
        cursor.resetCursor(&cursor);
    } else if (context->offendingMachineContext) {
        kssc_initWithMachineContext(&cursor, 128, context->offendingMachineContext);
    } else { goto persist; }
    for (unsigned visited = 0; visited < 128 && cursor.advanceCursor(&cursor); visited++) {
        if (!cursor.symbolicate(&cursor) || !cursor.stackEntry.imageAddress) continue;
        KSBinaryImage image;
        if (!ksdl_binaryImageForHeader((void *)cursor.stackEntry.imageAddress, NULL, &image) || !image.uuid) continue;
        if (cursor.stackEntry.address < cursor.stackEntry.imageAddress) continue;
        NativeFrame *frame = &record.frames[record.count++];
        for (int i = 0; i < 16; i++) frame->uuid[i] = image.uuid[i];
        frame->offset = cursor.stackEntry.address - cursor.stackEntry.imageAddress;
    }
persist:;
    const char *bytes = (const char *)&record;
    size_t remaining = sizeof(record);
    while (remaining) {
        ssize_t n = write(pendingFD, bytes, remaining);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) break;
        remaining -= (size_t)n; bytes += n;
    }
    // KSCrash retains ownership of terminating/forwarding the actual exception.
}

@implementation NativeCrashCapture
+ (BOOL)installAtPath:(NSString *)path metadata:(NSDictionary<NSString *,id> *)metadata {
    if (installed) return YES;
    NSFileManager *fm = NSFileManager.defaultManager;
    if (![fm createDirectoryAtPath:path withIntermediateDirectories:YES attributes:@{NSFileProtectionKey:NSFileProtectionCompleteUntilFirstUserAuthentication} error:nil]) return NO;
    NSURL *url = [NSURL fileURLWithPath:path isDirectory:YES];
    if (![url setResourceValue:@YES forKey:NSURLIsExcludedFromBackupKey error:nil]) return NO;
    NSString *identifier = NSUUID.UUID.UUIDString;
    NSString *base = [path stringByAppendingPathComponent:identifier];
    NSData *meta = [NSJSONSerialization dataWithJSONObject:metadata options:0 error:nil];
    if (![meta writeToFile:[base stringByAppendingString:@".meta.json"] options:NSDataWritingAtomic | NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication error:nil]) return NO;
    pendingFD = open([[base stringByAppendingString:@".pending"] fileSystemRepresentation], O_WRONLY | O_CREAT | O_EXCL, 0600);
    if (pendingFD < 0) { [self acknowledge:identifier atPath:path]; return NO; }
    KSCrashConfiguration *config = [KSCrashConfiguration new];
    config.installPath = [path stringByAppendingPathComponent:@"engine"];
    config.monitors = KSCrashMonitorTypeMachException | KSCrashMonitorTypeSignal | KSCrashMonitorTypeNSException;
    config.enableMemoryIntrospection = NO; config.enableQueueNameSearch = NO;
    config.addConsoleLogToReport = NO; config.printPreviousLogOnStartup = NO;
    config.enableSwapCxaThrow = NO;
    config.reportStoreConfiguration.maxReportCount = NSIntegerMax;
    config.willWriteReportCallback = capture;
    installed = [[KSCrash sharedInstance] installWithConfiguration:config error:nil];
    if (!installed) { close(pendingFD); pendingFD = -1; [self acknowledge:identifier atPath:path]; }
    return installed;
}
+ (NSArray<NSDictionary<NSString *,id> *> *)pendingAtPath:(NSString *)path {
    NSMutableArray *rows = [NSMutableArray new];
    NSFileManager *fm = NSFileManager.defaultManager;
    NSTimeInterval cutoff = NSDate.date.timeIntervalSince1970 - 7 * 24 * 60 * 60;
    // Run once before installing this process's slot. Never purge a live slot.
    for (NSString *name in [fm contentsOfDirectoryAtPath:path error:nil]) {
        if (![name hasSuffix:@".meta.json"]) continue;
        NSString *identifier = [name substringToIndex:name.length - 10];
        if (![[NSUUID alloc] initWithUUIDString:identifier]) continue;
        NSString *base = [path stringByAppendingPathComponent:identifier];
        NSData *data = [NSData dataWithContentsOfFile:[base stringByAppendingString:@".pending"]];
        NativeRecord value;
        if (data.length != sizeof(value)) { [self acknowledge:identifier atPath:path]; continue; }
        [data getBytes:&value length:sizeof(value)];
        if (value.magic != 0x52435143 || value.version != 1 || value.count > 128 || value.occurredAtMs / 1000.0 < cutoff) {
            [self acknowledge:identifier atPath:path]; continue;
        }
        NSData *meta = [NSData dataWithContentsOfFile:[base stringByAppendingString:@".meta.json"]];
        id object = meta ? [NSJSONSerialization JSONObjectWithData:meta options:0 error:nil] : nil;
        if (![object isKindOfClass:NSDictionary.class]) { [self acknowledge:identifier atPath:path]; continue; }
        NSMutableDictionary *row = [object mutableCopy];
        row[@"occurredAtMs"] = @(value.occurredAtMs);
        row[@"signal"] = @(MAX(0,value.signal)); row[@"errorType"] = [NSString stringWithFormat:@"mach_%d", value.machType];
        NSMutableArray *frames = [NSMutableArray new];
        for (uint32_t i=0; i<value.count; i++) {
            NSUUID *uuid = [[NSUUID alloc] initWithUUIDBytes:value.frames[i].uuid];
            [frames addObject:@{@"imageUuid":uuid.UUIDString, @"offset":@(value.frames[i].offset)}];
        }
        row[@"frames"] = frames;
        [rows addObject:@{@"identifier":identifier, @"record":row}];
    }
    return rows;
}
+ (void)acknowledge:(NSString *)identifier atPath:(NSString *)path {
    if (![[NSUUID alloc] initWithUUIDString:identifier]) return;
    NSString *base = [path stringByAppendingPathComponent:identifier];
    for (NSString *suffix in @[@".pending",@".meta.json"]) [NSFileManager.defaultManager removeItemAtPath:[base stringByAppendingString:suffix] error:nil];
}
@end
